import FetchShared
import SwiftUI

/// A movie or show: backdrop, details, MDBList ratings when the profile has them on, Play or
/// Continue, Mark watched, the Trailer, the Trakt and MDBList watchlists and lists and Simkl's lists when they are connected, a
/// show's seasons and episodes, then More like this and Trakt's comments, as on the Android TV app.
struct DetailView: View {
    let type: String
    let id: String
    let name: String
    /// Opened by Play on the card that ends a movie: the title starts as Play or Continue would.
    var playOnLoad = false
    /// With [playOnLoad], the episode to start (from the queue) instead of the one Play would pick.
    var playVideoId: String? = nil
    /// With [playOnLoad], start it from the beginning rather than where it was stopped
    /// (Continue Watching's "Start from beginning").
    var fromStart = false
    /// With [playOnLoad], open the sources list rather than Play's own pick ("Play manually").
    var manual = false

    @EnvironmentObject private var store: AddonStore
    @Environment(\.cardMetrics) private var metrics
    /// Handed on to the sources this page opens itself, for the card that ends a movie.
    @Environment(\.openRoute) private var openRoute
    @State private var meta: MetaDetail?
    /// What [playOnLoad] opened, once the title was read.
    @State private var started: ShuffleTarget?
    @State private var startedMovie: MetaDetail?
    /// [playOnLoad] ran: coming back from the sources page doesn't open them again.
    @State private var autoStarted = false
    /// What [started] or [startedMovie] opens plays from the beginning ("Start from beginning").
    @State private var startsOver = false
    /// What [started] or [startedMovie] opens is the sources list, not Play's own pick ("Play manually").
    @State private var startsManual = false
    /// The profile's rating of the title (0: none), once read, while Trakt or Simkl is connected.
    @State private var userRating: Int?
    @State private var rating = false
    /// The whole plot, opened from "Read more".
    @State private var readingPlot = false
    @State private var error: String?
    @State private var season = 0
    /// Where it is on Trakt: the watchlist and each list. Nil until read, or without Trakt.
    @State private var membership: ListMembership?
    @State private var related: [MetaSummary] = []
    /// The movie collection the title belongs to on TMDB, when the profile uses TMDB's collections.
    @State private var collection: TitleCollectionSummary?
    @State private var comments: [TraktCommentSummary] = []
    /// Where it is on MDBList: the watchlist and each of the profile's own lists.
    @State private var mdbListMembership: ListMembership?
    /// Where the title is on the Fetch website's watchlist and lists, while paired.
    @State private var fetchMembership: ListMembership?
    /// Which of Simkl's lists it's on (Watching, Plan to watch, ...), while Simkl is connected.
    @State private var simklPlacement: SimklPlacement?
    @State private var choosingSimkl = false
    /// The service whose lists sheet is open.
    @State private var choosingLists: ListService?
    /// The profile's lists kept on this Apple TV (no website account), as the Android TV's local library.
    @State private var localMembership: ListMembership?
    @State private var choosingLocalLists = false
    @State private var openComment: TraktCommentSummary?
    /// "Mark as watched on…" open for a movie or an episode.
    @State private var watchedOn: WatchedOnTarget?
    /// The episode whose Trakt comments are open.
    @State private var episodeComments: EpisodeSummary?
    /// The show's episodes' IMDb ratings (the Android TV's Ratings section), once read.
    @State private var episodeRatings: [EpisodeRatingSummary] = []
    @State private var ratingsSeason: Int?
    /// A Trakt or MDBList change that didn't go through, and why.
    @State private var traktError: String?
    /// MDBList's ratings, in the profile's order; none while they load or when they're off.
    @State private var ratings: [RatingBadge] = []
    /// The trailer playing, full screen.
    @State private var trailer: TrailerItem?
    /// The trailers to try, best first: TMDB's, then the addon's (the addon's until TMDB answers).
    @State private var trailerIds: [String] = []
    /// The trailer playing by itself, in place of the page or behind it.
    @StateObject private var autoTrailer = AutoTrailer()
    /// What Play would start, named under the buttons (the Android TV's Best match preview).
    @StateObject private var bestMatch = BestMatchPreviewLookup()
    /// The show's shuffle, while the profile offers Shuffle (nil otherwise, and for a movie).
    @State private var shuffle: ShuffleSummary?
    /// The episode shuffle picked for this visit, while it's on.
    @State private var shufflePick: ShufflePick?
    @State private var choosingShuffle = false
    /// The shuffled episode chosen in the Shuffle sheet, opened once the sheet has closed.
    @State private var shuffleTarget: ShuffleTarget?
    /// The page's first button (Continue, Play, else the Trailer) has focus: the trailer's
    /// autoplay timer runs while it keeps it.
    @FocusState private var firstButtonFocused: Bool

    /// More like this without the profile's "Not interested" titles.
    private var visibleRelated: [MetaSummary] {
        _ = store.hiddenVersion
        return store.kit.visibleSuggestions(items: related)
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            backdrop
            if let meta {
                content(meta)
                    .opacity(autoTrailer.mode == .inPlace ? 0 : 1)
                    .animation(.easeInOut(duration: 0.4), value: autoTrailer.mode)
            } else if let error {
                MessageView(message: error) { Task { await load() } }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task { await load() }
        // Asks again whenever the video Play starts changes (Continue Watching or shuffle moved on).
        .onChange(of: meta.flatMap { playVideoId($0) }) { _, videoId in
            if let meta, let videoId {
                bestMatch.show(kit: store.kit, type: meta.type, contentId: meta.id, videoId: videoId)
                bestMatch.playFocusChanged(firstButtonFocused)
            }
        }
        .onChange(of: firstButtonFocused) { _, focused in
            // Play holding focus is a sign the viewer means to play: the lookup asks sooner.
            bestMatch.playFocusChanged(focused && meta.flatMap { playVideoId($0) } != nil)
            if focused, let meta {
                autoTrailer.focused(kit: store.kit, ytIds: trailerIds, settings: store.kit.trailerAutoplay)
            } else {
                autoTrailer.interacted()
            }
        }
        // TMDB's trailers can arrive after the first button got focus: the wait takes them up.
        .onChange(of: trailerIds) { _, ids in
            if firstButtonFocused {
                autoTrailer.candidatesChanged(kit: store.kit, ytIds: ids, settings: store.kit.trailerAutoplay)
            }
        }
        // While it plays in place of the page, Back stops it rather than act. Play/Pause stops it
        // wherever it plays, behind the page too.
        .onExitCommand(perform: stopsTrailerInPlace)
        .onPlayPauseCommand(perform: stopsTrailer)
        .onVoiceOverStart { autoTrailer.stop() }
        .onDisappear {
            autoTrailer.pageClosed()
            bestMatch.pause()
        }
        .onAppear {
            // Back from the sources or a title further on: wait again for this page's video.
            if let meta, let videoId = playVideoId(meta) {
                bestMatch.show(kit: store.kit, type: meta.type, contentId: meta.id, videoId: videoId)
            }
        }
        .sheet(isPresented: $choosingLocalLists) {
            if let meta, let localMembership {
                ListsSheet(title: tr("Lists"), membership: localMembership, apply: { list in
                    // A list deleted meanwhile: the sheet shows the lists as they are now.
                    store.kit.setLocalListed(
                        listId: list.key, type: meta.type, id: meta.id, name: meta.name, poster: meta.poster, on: !list.contains
                    ) ?? store.kit.localListMembership(type: meta.type, id: meta.id)
                }) { self.localMembership = $0 }
            }
        }
        .sheet(item: $choosingLists) { service in
            if let meta {
                switch service {
                case .fetch:
                    if let fetchMembership {
                        ListsSheet(title: tr("%@ Lists", service.name), membership: fetchMembership, apply: { list in
                            try await store.kit.listOnFetch(meta, listKey: list.key, on: !list.contains)
                        }) { self.fetchMembership = $0 }
                    }
                case .trakt:
                    if let membership {
                        ListsSheet(title: tr("Trakt lists"), membership: membership, apply: { list in
                            try await store.kit.listOnTrakt(meta, listId: list.id, on: !list.contains)
                        }) { self.membership = $0 }
                    }
                case .mdblist:
                    if let mdbListMembership {
                        ListsSheet(title: tr("MDBList lists"), membership: mdbListMembership, apply: { list in
                            try await store.kit.listOnMdbList(meta, listId: list.id, on: !list.contains)
                        }) { self.mdbListMembership = $0 }
                    }
                }
            }
        }
        .sheet(isPresented: $choosingSimkl) {
            if let meta, let simklPlacement {
                SimklSheet(name: meta.name, placement: simklPlacement, move: { status in
                    try await store.kit.moveOnSimkl(meta, status: status)
                }) { self.simklPlacement = $0 }
            }
        }
        .sheet(item: Binding(get: { openComment.map(CommentItem.init) }, set: { openComment = $0?.comment })) { item in
            CommentSheet(comment: item.comment)
        }
        .sheet(isPresented: $choosingShuffle) {
            if let meta, let shuffle {
                ShuffleSheet(meta: meta, settings: shuffle, play: { episode, includeWatched in
                    store.kit.setShuffle(contentId: meta.id, enabled: true, includeWatched: includeWatched)
                    self.shuffle = store.kit.shuffleSettings(contentId: meta.id)
                    shuffleTarget = ShuffleTarget(meta: meta, episode: episode)
                }, stop: {
                    store.kit.setShuffle(contentId: meta.id, enabled: false, includeWatched: shuffle.includeWatched)
                    self.shuffle = store.kit.shuffleSettings(contentId: meta.id)
                    shufflePick = nil
                })
            }
        }
        .navigationDestination(item: $shuffleTarget) { target in
            SourcesView(meta: target.meta, videoId: target.episode.id, title: target.title)
                .environment(\.openRoute, openRoute)
        }
        .navigationDestination(item: $started) { target in
            SourcesView(meta: target.meta, videoId: target.episode.id, title: target.title, fromStart: startsOver, manual: startsManual)
                .environment(\.openRoute, openRoute)
        }
        .navigationDestination(item: $startedMovie) { movie in
            SourcesView(meta: movie, videoId: movie.id, title: movie.name, fromStart: startsOver, manual: startsManual)
                .environment(\.openRoute, openRoute)
        }
        .sheet(item: $watchedOn) { target in
            if let meta {
                WatchedOnSheet(target: target, hasReleaseDate: store.kit.hasReleaseDate(contentId: meta.id, videoId: target.videoId)) { choice, day in
                    if let updated = store.kit.setWatchedOn(contentId: meta.id, videoIds: target.videoIds, choice: choice, day: day) {
                        self.meta = updated
                    }
                    store.refreshProgress()
                }
            }
        }
        .sheet(item: Binding(get: { episodeComments.map(EpisodeItem.init) }, set: { episodeComments = $0?.episode })) { item in
            if let meta {
                EpisodeCommentsSheet(meta: meta, episode: item.episode)
            }
        }
        .sheet(isPresented: $rating) {
            if let meta {
                RatingSheet(type: meta.type, id: meta.id, name: meta.name) { userRating = $0 }
            }
        }
        .sheet(isPresented: $readingPlot) {
            if let overview = meta?.overview {
                ScrollView {
                    VStack(alignment: .leading, spacing: 24) {
                        Text(verbatim: meta?.name ?? name).font(.title2.bold())
                        Text(verbatim: overview)
                    }
                    .frame(maxWidth: 1200, alignment: .leading)
                    .padding(80)
                }
            }
        }
        .fullScreenCover(item: $trailer) { item in
            TrailerPlayer(ytIds: item.ytIds, title: meta?.name ?? name)
        }
        .onAppear {
            store.refreshProgress()
            // Back from an episode: shuffle picks the next one, as on the Android TV.
            if meta != nil { Task { await pickShuffled(again: true) } }
        }
    }

    /// The show's shuffle as saved, and this visit's episode while it's on.
    private func pickShuffled(again: Bool) async {
        guard let meta, meta.isSeries, store.kit.shuffleAvailable else {
            shuffle = nil
            shufflePick = nil
            return
        }
        let settings = store.kit.shuffleSettings(contentId: meta.id)
        shuffle = settings
        guard settings.enabled else {
            shufflePick = nil
            return
        }
        // Fails quietly: Play falls back to Continue Watching's episode.
        shufflePick = try? await store.kit.loadShufflePick(type: meta.type, id: meta.id, includeWatched: settings.includeWatched, again: again)
    }

    /// Stops the trailer playing in place of the page; nil (the command acts as usual) otherwise.
    private var stopsTrailerInPlace: (() -> Void)? {
        guard autoTrailer.mode == .inPlace else { return nil }
        return { autoTrailer.interacted() }
    }

    private var stopsTrailer: (() -> Void)? {
        guard autoTrailer.mode != .off else { return nil }
        return { autoTrailer.stop() }
    }

    /// The backdrop, or the trailer playing by itself in its place (shaded as the backdrop is
    /// when it plays behind the page).
    @ViewBuilder
    private var backdrop: some View {
        let shade = LinearGradient(colors: [.black.opacity(0.95), .black.opacity(0.6)], startPoint: .leading, endPoint: .trailing)
        if let player = autoTrailer.player, autoTrailer.mode != .off, !autoTrailer.paused {
            TrailerVideoLayer(player: player)
                .ignoresSafeArea()
                .overlay(autoTrailer.mode == .background ? shade : nil)
                .ignoresSafeArea()
                .transition(.opacity)
        } else if let background = meta?.background {
            RemoteImage(url: background, placeholder: "")
                .ignoresSafeArea()
                .overlay(shade)
                .ignoresSafeArea()
        }
    }

    private func content(_ meta: MetaDetail) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                Text(meta.name).font(.largeTitle.bold())
                    .background(GeometryReader { geometry in
                        Color.clear.preference(key: TitleOffsetKey.self, value: geometry.frame(in: .named(Self.scrollSpace)).minY)
                    })
                Text(facts(meta)).foregroundStyle(.secondary)
                if !ratings.isEmpty {
                    ratingsRow
                }
                if let overview = meta.overview {
                    // A long plot is cut at six lines; selecting it reads the rest, as the
                    // Android TV's "Read more".
                    if overview.count > 420 {
                        Button { readingPlot = true } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(overview).lineLimit(6)
                                Text(tr("Read more")).font(.caption.bold()).foregroundStyle(.secondary)
                            }
                            .frame(maxWidth: 1100, alignment: .leading)
                        }
                        .buttonStyle(.plain)
                    } else {
                        Text(overview).frame(maxWidth: 1100, alignment: .leading).lineLimit(6)
                    }
                }
                let companies = shownCompanies(meta)
                if !companies.isEmpty {
                    companiesRow(companies)
                } else if let madeBy = madeBy(meta) {
                    Text(verbatim: madeBy).font(.callout).foregroundStyle(.secondary).lineLimit(2)
                }
                actions(meta)
                if let line = bestMatchLine(meta) {
                    Text(line).font(.callout).foregroundStyle(.secondary)
                }
                if let traktError {
                    Text(traktError).font(.caption).foregroundStyle(.red)
                        .announced(traktError)
                }
                if meta.isSeries {
                    seasons(meta)
                    if !episodeRatings.isEmpty {
                        ratingsSection(meta)
                    }
                }
                if !meta.cast.isEmpty {
                    PosterRow(title: tr("Cast"), items: meta.cast) { person in
                        NavigationLink(value: Route.person(id: Int(person.tmdbId), name: person.name)) {
                            VStack(spacing: 10) {
                                RemoteImage(url: person.photo, placeholder: person.name)
                                    .frame(width: 160, height: 160)
                                    .clipShape(Circle())
                                Text(verbatim: person.name).font(.caption).lineLimit(1)
                                Text(verbatim: person.job.map { tr($0) } ?? person.character ?? " ")
                                    .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }
                            .frame(width: 200)
                        }
                        .buttonStyle(.borderless)
                    }
                }
                if let collection, !collection.titles.isEmpty {
                    PosterRow(title: collection.name, items: collection.titles) { item in
                        VStack(alignment: .leading, spacing: 10) {
                            NavigationLink(value: Route.detail(type: item.type, id: item.id, name: item.name)) {
                                PosterLabel(name: item.name, poster: item.poster, fallback: item.posterFallback)
                            }
                            .posterButton()
                            .posterActions(item)
                            Text(item.name).font(.caption).lineLimit(1).frame(width: metrics.posterWidth, alignment: .leading)
                        }
                    }
                }
                let suggested = visibleRelated
                if !suggested.isEmpty {
                    PosterRow(title: tr("More like this"), items: suggested) { item in
                        VStack(alignment: .leading, spacing: 10) {
                            NavigationLink(value: Route.detail(type: item.type, id: item.id, name: item.name)) {
                                PosterLabel(name: item.name, poster: item.poster, fallback: item.posterFallback)
                            }
                            .posterButton()
                            .posterActions(item, notInterested: true)
                            Text(item.name).font(.caption).lineLimit(1).frame(width: metrics.posterWidth, alignment: .leading)
                        }
                    }
                }
                if !comments.isEmpty {
                    commentsRow
                }
            }
            .padding(60)
        }
        .coordinateSpace(name: Self.scrollSpace)
        // Scrolled down past the top: a trailer playing behind the page pauses, if the profile says so.
        .onPreferenceChange(TitleOffsetKey.self) { offset in
            autoTrailer.scrolled(down: offset < -200)
        }
    }

    private static let scrollSpace = "detail"

    /// The year (a movie's full release date with the profile's Full release date on), runtime,
    /// IMDb and TMDB ratings (unless the profile hides ratings) and genres, as the Android TV's hero.
    private func facts(_ meta: MetaDetail) -> String {
        var parts: [String] = []
        if store.layout.fullReleaseDate, !meta.isSeries, let full = ReleaseDate.full(meta.released) {
            parts.append(full)
        } else if let year = meta.releaseInfo {
            parts.append(year)
        }
        if let runtime = meta.runtime { parts.append(runtime) }
        if store.layout.imdbRatings, let rating = meta.imdbRating { parts.append("IMDb \(rating)") }
        if store.layout.imdbRatings, let rating = meta.tmdbRating { parts.append("TMDB \(rating)") }
        parts.append(contentsOf: meta.genres.prefix(3))
        return parts.joined(separator: " · ")
    }

    /// "Network: HBO · Production: A24", when known (TMDB's networks and production companies,
    /// as the profile's switches allow).
    private func madeBy(_ meta: MetaDetail) -> String? {
        var parts: [String] = []
        if !meta.networks.isEmpty { parts.append(tr("Network") + ": " + meta.networks.prefix(3).joined(separator: ", ")) }
        if !meta.studios.isEmpty { parts.append(tr("Production") + ": " + meta.studios.prefix(3).joined(separator: ", ")) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// The networks and studios the page names that TMDB knows by id, each opening its titles.
    private func shownCompanies(_ meta: MetaDetail) -> [CompanySummary] {
        let named = Set(meta.networks + meta.studios)
        return store.kit.titleCompanies(contentId: meta.id).filter { named.contains($0.name) }
    }

    /// The networks and studios as the Android TV's company logos: each opens its titles on TMDB.
    private func companiesRow(_ companies: [CompanySummary]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 24) {
                ForEach(Array(companies.enumerated()), id: \.offset) { _, company in
                    NavigationLink(value: Route.company(kind: company.kind, id: Int(company.tmdbId), name: company.name)) {
                        Group {
                            if let logo = company.logo {
                                AsyncImage(url: URL(string: logo)) { image in
                                    image.resizable().scaledToFit()
                                } placeholder: {
                                    Text(verbatim: company.name).font(.callout)
                                }
                                .frame(width: 160, height: 56)
                            } else {
                                Text(verbatim: company.name).font(.callout).lineLimit(1)
                            }
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .background(.white.opacity(company.logo == nil ? 0 : 0.85), in: RoundedRectangle(cornerRadius: 10))
                    }
                    .buttonStyle(.card)
                    .accessibilityLabel(Text(verbatim: "\(company.isNetwork ? tr("Network") : tr("Production")): \(company.name)"))
                }
            }
            .padding(.vertical, 12)
        }
    }

    /// The title's Continue Watching entry, for Play and Continue: never a Next Up episode that
    /// hasn't aired (it shows on Home with the profile's unaired Next Up on, but nothing plays it yet).
    private func watchingEntry(_ id: String) -> ProgressSummary? {
        store.continueWatching.first { $0.contentId == id && !$0.upcoming }
    }

    /// The video Play (or Continue) starts: the shuffled episode, the one Continue Watching
    /// names, the movie, or for a show with nothing in Continue Watching its next to watch.
    private func playVideoId(_ meta: MetaDetail) -> String? {
        let progress = watchingEntry(meta.id)
        if progress == nil || progress?.upNext == true, let episode = shufflePick?.episode { return episode.id }
        if let progress { return progress.videoId }
        return meta.isSeries ? nextToWatch(meta)?.videoId : meta.id
    }

    /// A show's Play with nothing in Continue Watching (removed from it, watched to the end, or
    /// not started), as the Android TV's next to watch: "Resume S1 E3", "Next S1 E4" or "Play S1 E1".
    private func nextToWatch(_ meta: MetaDetail) -> NextToWatchSummary? {
        guard meta.isSeries else { return nil }
        // Read again when a mark changes the page or Continue Watching changes.
        _ = store.continueWatching.count
        return store.kit.nextToWatch(contentId: meta.id)
    }

    private func nextLabel(_ next: NextToWatchSummary) -> String {
        let season = "\(next.season)", episode = "\(next.episode)"
        if next.isResume { return tr("Resume S%@ E%@", season, episode) }
        if next.isNext { return tr("Next S%@ E%@", season, episode) }
        return tr("Play S%@ E%@", season, episode)
    }

    /// The episode [videoId] of [meta], with its title for the sources page.
    private func episodeTarget(_ meta: MetaDetail, _ videoId: String) -> ShuffleTarget? {
        meta.seasons.flatMap(\.episodes).first { $0.id == videoId }.map { ShuffleTarget(meta: meta, episode: $0) }
    }

    /// Whether Play would resume a point part-way through rather than start.
    private func resumes(_ meta: MetaDetail, progress: ProgressSummary?, next: NextToWatchSummary?) -> Bool {
        if let progress { return !progress.upNext }
        return next?.isResume == true
    }

    /// "Start from beginning" on Play's long press, when it would resume, as the Android TV's.
    private func startOver(_ meta: MetaDetail, videoId: String) {
        startsOver = true
        startsManual = false
        if meta.isSeries {
            started = episodeTarget(meta, videoId)
        } else {
            startedMovie = meta
        }
    }

    /// "Play manually" on Play's long press, as the Android TV offers it: only when Play would
    /// otherwise pick a source by itself (Auto stream selection, or a show's remembered release).
    private func canPlayManually(_ meta: MetaDetail, videoId: String) -> Bool {
        !store.isSimple && store.kit.autoPlayActive(contentId: meta.id, videoId: videoId)
    }

    /// Opens [videoId]'s sources list, without Play's own pick or the last link.
    private func playManually(_ meta: MetaDetail, videoId: String) {
        startsOver = false
        startsManual = true
        if meta.isSeries {
            started = episodeTarget(meta, videoId)
        } else {
            startedMovie = meta
        }
    }

    /// "4K · DV · Atmos · Cached" under the buttons once the pick for Play's video is known, or
    /// "No sources found" once the addons have answered with nothing to play.
    private func bestMatchLine(_ meta: MetaDetail) -> String? {
        guard let preview = bestMatch.preview, preview.videoId == playVideoId(meta) else { return nil }
        // "Reuse last link" or the show's release group picks the file, not the ranking: say which.
        if let decidedBy = preview.decidedBy { return tr(decidedBy) }
        if !preview.hasPick { return preview.isFinal ? tr("No sources found") : nil }
        // A Simple profile reads it in plain words, as on the Android TV: "Best picture · Cinema sound · Starts now".
        if store.isSimple {
            return store.kit.plainSpecLine(
                labels: preview.labels, isCached: preview.isCached, cachedLabel: tr("Cached"),
                bestPicture: tr("Best picture"), hdPicture: tr("HD picture"), sdPicture: tr("SD picture"),
                cinemaSound: tr("Cinema sound"), surroundSound: tr("Surround sound"), startsNow: tr("Starts now")
            )
        }
        let parts = preview.labels + (preview.isCached ? [tr("Cached")] : [])
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// What the Sources button says, as the Android TV's `sourcesLabel`: how many sources there are
    /// once the Best match search for the movie has finished, so the list is a known size before
    /// it opens ("12 sources", in the language's plural form), or that every one was ruled out or
    /// none came back.
    private func sourcesLabel(_ meta: MetaDetail) -> String {
        guard let preview = bestMatch.preview, preview.videoId == meta.id, preview.isFinal else { return tr("Sources") }
        let count = Int(preview.sourceCount)
        if !preview.hasPick {
            return count == 0 ? tr("No sources found") : trCount("All %ld sources ruled out", count)
        }
        return count > 0 ? trCount("%ld sources", count) : tr("Sources")
    }

    /// Play, or Continue where Continue Watching says, as on the TV.
    @ViewBuilder
    private func actions(_ meta: MetaDetail) -> some View {
        let progress = watchingEntry(meta.id)
        // While shuffle is on, Play is its episode, unless one is part-watched (as on the Android TV).
        let shuffled = (progress == nil || progress?.upNext == true) ? shufflePick?.episode : nil
        let next = shuffled == nil && progress == nil ? nextToWatch(meta) : nil
        HStack(spacing: 30) {
            if let shuffled {
                NavigationLink(value: Route.sources(meta, videoId: shuffled.id, title: ShuffleTarget(meta: meta, episode: shuffled).title)) {
                    Label(tr("Play %@", "S\(shuffled.season) E\(shuffled.episode)"), systemImage: "shuffle")
                }
                .focused($firstButtonFocused)
                .contextMenu {
                    if canPlayManually(meta, videoId: shuffled.id) {
                        Button(tr("Play manually")) { playManually(meta, videoId: shuffled.id) }
                    }
                }
            } else if let progress {
                NavigationLink(value: Route.sources(meta, videoId: progress.videoId, title: title(meta, progress))) {
                    Label(resumeLabel(progress), systemImage: "play.fill")
                }
                .focused($firstButtonFocused)
                .contextMenu {
                    if canPlayManually(meta, videoId: progress.videoId) {
                        Button(tr("Play manually")) { playManually(meta, videoId: progress.videoId) }
                    }
                    if resumes(meta, progress: progress, next: nil) {
                        Button(tr("Start from beginning")) { startOver(meta, videoId: progress.videoId) }
                    }
                }
            } else if let next, let target = episodeTarget(meta, next.videoId) {
                // Nothing in Continue Watching: Play still starts the show, as on the Android TV.
                NavigationLink(value: Route.sources(meta, videoId: next.videoId, title: target.title)) {
                    Label(nextLabel(next), systemImage: "play.fill")
                }
                .focused($firstButtonFocused)
                .contextMenu {
                    if canPlayManually(meta, videoId: next.videoId) {
                        Button(tr("Play manually")) { playManually(meta, videoId: next.videoId) }
                    }
                    if next.isResume {
                        Button(tr("Start from beginning")) { startOver(meta, videoId: next.videoId) }
                    }
                }
            }
            // A Simple profile sees no sources: a part-watched movie has Continue alone.
            if !meta.isSeries && !(store.isSimple && progress != nil) {
                NavigationLink(value: Route.sources(meta, videoId: meta.id, title: meta.name)) {
                    Label(progress == nil ? tr("Play") : sourcesLabel(meta), systemImage: progress == nil ? "play.fill" : "list.bullet")
                }
                .firstButton(progress == nil, $firstButtonFocused)
                // With progress this is already the list; as Play it can pick by itself.
                .contextMenu {
                    if progress == nil, canPlayManually(meta, videoId: meta.id) {
                        Button(tr("Play manually")) { playManually(meta, videoId: meta.id) }
                    }
                }
            }
            if !meta.isSeries {
                Button {
                    setWatched(meta, videoIds: [], watched: !meta.watched)
                } label: {
                    Label(meta.watched ? tr("Watched") : tr("Mark watched"), systemImage: meta.watched ? "checkmark.circle.fill" : "checkmark.circle")
                }
                // Hold Select: "Mark as watched on…", as the Android TV's.
                .contextMenu {
                    if !meta.watched && !store.isSimple {
                        Button(tr("Mark as watched on…")) {
                            watchedOn = WatchedOnTarget(videoIds: [], videoId: meta.id, title: tr("When did you watch %@?", meta.name))
                        }
                    }
                }
            }
            // TMDB's trailers, then the addon's, as on the Android TV (Settings > Layout turns it off).
            if !trailerIds.isEmpty, store.kit.showsTrailerButton {
                Button {
                    autoTrailer.stop()
                    trailer = TrailerItem(ytIds: trailerIds)
                } label: {
                    Label("Trailer", systemImage: "film")
                }
                .firstButton(progress == nil && shuffled == nil && next == nil && meta.isSeries, $firstButtonFocused)
            }
            if meta.isSeries, let shuffle {
                Button {
                    choosingShuffle = true
                } label: {
                    Label(shuffleLabel(shuffle), systemImage: "shuffle")
                }
            }
            // Rate on Trakt and Simkl while one is connected, as the Android TV's title page.
            if !store.isSimple, !store.kit.ratingProviders.isEmpty {
                Button {
                    rating = true
                } label: {
                    if let userRating, userRating > 0 {
                        Label(tr("Your rating: %@/10", "\(userRating)"), systemImage: "star.fill")
                    } else {
                        Label(tr("Rate"), systemImage: "star")
                    }
                }
            }
            if let fetchMembership {
                listButtons(meta, service: .fetch, membership: fetchMembership)
            }
            if let membership {
                listButtons(meta, service: .trakt, membership: membership)
            }
            if let mdbListMembership {
                listButtons(meta, service: .mdblist, membership: mdbListMembership)
            }
            if let localMembership, !localMembership.lists.isEmpty {
                Button {
                    choosingLocalLists = true
                } label: {
                    Label(tr("Lists"), systemImage: "list.bullet.rectangle")
                }
            }
            if let simklPlacement {
                Button {
                    choosingSimkl = true
                } label: {
                    if simklPlacement.status.isEmpty {
                        Label { Text(verbatim: "Simkl") } icon: { Image(systemName: "plus.rectangle.on.rectangle") }
                    } else {
                        Label { Text(verbatim: "Simkl · \(tr(simklPlacement.name))") } icon: { Image(systemName: "rectangle.stack.fill") }
                    }
                }
            }
        }
    }

    /// A service's watchlist button, and its lists when the profile has any. Named for the
    /// service when both Trakt and MDBList are connected.
    @ViewBuilder
    private func listButtons(_ meta: MetaDetail, service: ListService, membership: ListMembership) -> some View {
        // Named for each service when more than one shows its buttons.
        let named = [fetchMembership, self.membership, mdbListMembership].compactMap { $0 }.count > 1
        Button {
            Task { await watchlist(meta, service: service, on: !membership.watchlisted) }
        } label: {
            Label(watchlistLabel(service: named ? service : nil, on: membership.watchlisted), systemImage: membership.watchlisted ? "bookmark.fill" : "bookmark")
        }
        if !membership.lists.isEmpty {
            Button {
                choosingLists = service
            } label: {
                Label(named ? tr("%@ Lists", service.name) : tr("Lists"), systemImage: "list.bullet.rectangle")
            }
        }
    }

    /// MDBList's ratings: each provider's score, with Rotten Tomatoes' verdict under its two.
    private var ratingsRow: some View {
        HStack(alignment: .top, spacing: 36) {
            ForEach(ratings, id: \.provider) { rating in
                VStack(alignment: .leading, spacing: 4) {
                    Text(rating.text).font(.title3.bold())
                    Text(rating.label).font(.caption).foregroundStyle(.secondary)
                    if let status = rating.status {
                        Text(status).font(.caption2).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// Trakt's most liked comments; a spoiler shows only once opened.
    private var commentsRow: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("Comments on Trakt").font(.headline)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 30) {
                    ForEach(Array(comments.enumerated()), id: \.offset) { _, comment in
                        Button {
                            openComment = comment
                        } label: {
                            VStack(alignment: .leading, spacing: 12) {
                                HStack {
                                    Text(comment.author).font(.headline).lineLimit(1)
                                    Spacer()
                                    if comment.rating > 0 {
                                        Label("\(comment.rating)/10", systemImage: "star.fill").font(.caption)
                                    }
                                }
                                Text(comment.spoiler ? tr("Contains spoilers. Open to read.") : comment.text)
                                    .font(.callout)
                                    .foregroundStyle(comment.spoiler ? .secondary : .primary)
                                    .lineLimit(5)
                                Spacer(minLength: 0)
                                Label("\(comment.likes)", systemImage: "hand.thumbsup").font(.caption2).foregroundStyle(.secondary)
                            }
                            .padding(24)
                            .frame(width: 520, height: 300, alignment: .topLeading)
                        }
                        .buttonStyle(.card)
                    }
                }
                .padding(.vertical, 24)
            }
        }
    }

    /// Play S1 E2 for Up Next, else Continue (with the episode for a series).
    private func resumeLabel(_ item: ProgressSummary) -> String {
        let tag = episodeTag(item)
        if tag.isEmpty { return item.upNext ? tr("Play") : tr("Continue") }
        return item.upNext ? tr("Play %@", tag) : tr("Continue %@", tag)
    }

    private func shuffleLabel(_ shuffle: ShuffleSummary) -> String {
        guard shuffle.enabled else { return tr("Shuffle") }
        return shuffle.includeWatched ? tr("Shuffle on · All episodes") : tr("Shuffle on · Unwatched episodes")
    }

    /// The watchlist button's label, with the service's name when both are connected.
    private func watchlistLabel(service: ListService?, on: Bool) -> String {
        guard let service else { return on ? tr("On Watchlist") : tr("Watchlist") }
        return on ? tr("On %@ Watchlist", service.name) : tr("%@ Watchlist", service.name)
    }

    /// Play, as the page's first button would: a movie's sources; a show's shuffle pick unless
    /// an episode is part-watched, else its episode in Continue Watching, else its first.
    private func start(_ meta: MetaDetail) {
        startsOver = fromStart
        startsManual = manual
        guard meta.isSeries else {
            startedMovie = meta
            return
        }
        let episodes = meta.seasons.flatMap { $0.episodes }
        let progress = watchingEntry(meta.id)
        let shuffled = (progress == nil || progress?.upNext == true) ? shufflePick?.episode : nil
        let queued = playVideoId.flatMap { id in episodes.first { $0.id == id } }
        // A queued episode the catalog no longer lists: the page stays, rather than another
        // episode playing in its place.
        if playVideoId != nil, queued == nil { return }
        // In order: the queued one, the shuffled pick, the one in progress, the next to watch, the
        // first of the first real season, the first of all. (Spelled out: one ?? chain is too
        // much for Swift's type checker.)
        let inProgress: EpisodeSummary? = progress.flatMap { p in episodes.first { $0.id == p.videoId } }
        let next: EpisodeSummary? = nextToWatch(meta).flatMap { n in episodes.first { $0.id == n.videoId } }
        let firstOfSeason: EpisodeSummary? = meta.seasons.first { $0.number != 0 }?.episodes.first
        let candidates: [EpisodeSummary?] = [queued, shuffled, inProgress, next, firstOfSeason, episodes.first]
        let episode: EpisodeSummary? = candidates.compactMap { $0 }.first
        if let episode { started = ShuffleTarget(meta: meta, episode: episode) }
    }

    private func episodeTag(_ item: ProgressSummary) -> String {
        item.season > 0 ? "S\(item.season) E\(item.episode)" : ""
    }

    private func title(_ meta: MetaDetail, _ item: ProgressSummary) -> String {
        guard item.season > 0 else { return meta.name }
        return "\(meta.name) · \(episodeTag(item))" + (item.episodeTitle.map { " · \($0)" } ?? "")
    }

    /// Holding a season's button, as on the Android TV: mark it watched (now or on a day) or
    /// unwatched, or every season before it watched.
    @ViewBuilder
    private func seasonMenu(_ meta: MetaDetail, _ item: SeasonSummary) -> some View {
        let unwatched = item.episodes.filter { !$0.watched }
        Button(unwatched.isEmpty ? tr("Mark %@ unwatched", item.name) : tr("Mark %@ watched", item.name)) {
            setWatched(meta, videoIds: item.episodes.map(\.id), watched: !unwatched.isEmpty)
        }
        if let first = unwatched.first {
            Button(tr("Mark season as watched on…")) {
                // "Release date" is each episode's own; it's offered when any of them has one.
                let dated = unwatched.first { store.kit.hasReleaseDate(contentId: meta.id, videoId: $0.id) } ?? first
                watchedOn = WatchedOnTarget(videoIds: unwatched.map(\.id), videoId: dated.id, wholeSeason: true,
                                            title: item.number > 0 ? tr("When did you watch season %@?", String(item.number)) : item.name)
            }
        }
        // Only the unwatched ones, so the rest keep when they were watched; specials don't count.
        let before = meta.seasons.filter { $0.number > 0 && $0.number < item.number }.flatMap(\.episodes).filter { !$0.watched }
        if !before.isEmpty {
            Button(tr("Mark previous seasons as watched")) {
                setWatched(meta, videoIds: before.map(\.id), watched: true)
            }
        }
    }

    private func seasons(_ meta: MetaDetail) -> some View {
        let all = meta.seasons
        let current = all.indices.contains(season) ? all[season] : all[0]
        return VStack(alignment: .leading, spacing: 24) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 20) {
                    ForEach(Array(all.enumerated()), id: \.offset) { index, item in
                        Button(item.name) { season = index }
                            .buttonStyle(.bordered)
                            .tint(index == season ? .white : .gray)
                            .chosen(index == season)
                            .contextMenu { seasonMenu(meta, item) }
                    }
                }
                .padding(.vertical, 12)
            }
            let seasonWatched = current.episodes.allSatisfy(\.watched)
            Button(seasonWatched ? tr("Mark %@ unwatched", current.name) : tr("Mark %@ watched", current.name)) {
                setWatched(meta, videoIds: current.episodes.map(\.id), watched: !seasonWatched)
            }
            LazyVStack(alignment: .leading, spacing: 16) {
                ForEach(current.episodes, id: \.id) { episode in
                    NavigationLink(value: Route.sources(meta, videoId: episode.id, title: "\(meta.name) · S\(episode.season) E\(episode.episode) · \(episode.title)")) {
                        // The profile's spoiler blur: an episode not watched yet shows a blurred
                        // still, "Episode N" for its title and no plot, as on the Android TV.
                        let hidden = store.layout.blurUnwatchedEpisodes && !episode.watched
                        HStack(spacing: 24) {
                            RemoteImage(url: episode.thumbnail, placeholder: "E\(episode.episode)")
                                .frame(width: 280, height: 158)
                                .blur(radius: hidden ? 24 : 0)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                                // How far the part-watched episode got, as on the Android TV's episode cards.
                                .overlay(alignment: .bottom) {
                                    if let fraction = partWatched(meta, episode) {
                                        ProgressView(value: fraction).tint(.white).padding(10)
                                    }
                                }
                            VStack(alignment: .leading, spacing: 8) {
                                Text(verbatim: hidden ? tr("Episode") + " \(episode.episode)" : "\(episode.episode). \(episode.title)").font(.headline)
                                if let released = episode.released {
                                    Text(released).font(.caption).foregroundStyle(.secondary)
                                }
                                if !hidden, let overview = episode.overview {
                                    Text(overview).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if episode.watched {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                                    .accessibilityLabel(Text("Watched"))
                            }
                        }
                        .padding(12)
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        if canPlayManually(meta, videoId: episode.id) {
                            Button(tr("Play manually")) { playManually(meta, videoId: episode.id) }
                        }
                        if partWatched(meta, episode) != nil {
                            Button(tr("Start from beginning")) { startOver(meta, videoId: episode.id) }
                        }
                        Button(episode.watched ? tr("Mark unwatched") : tr("Mark watched")) {
                            setWatched(meta, videoIds: [episode.id], watched: !episode.watched)
                        }
                        if !episode.watched {
                            Button(tr("Mark as watched on…")) {
                                watchedOn = WatchedOnTarget(videoIds: [episode.id], videoId: episode.id,
                                                            title: tr("When did you watch S%@ E%@?", String(episode.season), String(episode.episode)))
                            }
                        }
                        if !comments.isEmpty {
                            Button(tr("Open episode comments")) { episodeComments = episode }
                        }
                        Button("Mark watched up to here") {
                            // Every earlier episode, earlier seasons included; specials only up to a special.
                            let order = episode.season == 0 ? current.episodes : all.filter { $0.number > 0 }.flatMap(\.episodes)
                            let before = order.prefix { $0.id != episode.id }.map(\.id)
                            setWatched(meta, videoIds: before + [episode.id], watched: true)
                        }
                    }
                }
            }
        }
    }

    /// The show's episodes' IMDb ratings, a season at a time, as the Android TV's Ratings section:
    /// each episode's chip in the Android TV grid's colours.
    private func ratingsSection(_ meta: MetaDetail) -> some View {
        let seasons = Array(Set(episodeRatings.map { Int($0.season) })).sorted()
        let shown = ratingsSeason.flatMap { seasons.contains($0) ? $0 : nil } ?? seasons.first ?? 1
        let chips = episodeRatings.filter { Int($0.season) == shown }
        return VStack(alignment: .leading, spacing: 16) {
            Text(tr("Ratings")).font(.headline)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 16) {
                    ForEach(seasons, id: \.self) { number in
                        Button(tr("S%@", String(number))) { ratingsSeason = number }
                            .buttonStyle(.bordered)
                            .tint(number == shown ? .white : .gray)
                            .chosen(number == shown)
                    }
                }
                .padding(.vertical, 12)
            }
            Text(tr("Season %@ - %@ episodes", String(shown), String(chips.count))).font(.caption).foregroundStyle(.secondary)
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(130), spacing: 16), count: 10), alignment: .leading, spacing: 16) {
                ForEach(chips, id: \.episode) { chip in
                    VStack(spacing: 4) {
                        Text(tr("E%@", String(chip.episode))).font(.caption2)
                        Text(verbatim: chip.rating.formatted(.number.precision(.fractionLength(1)))).font(.headline)
                    }
                    .foregroundStyle(Color(argb: chip.textColor))
                    .frame(width: 130, height: 80)
                    .background(Color(argb: chip.color), in: RoundedRectangle(cornerRadius: 12))
                    .focusableText(cornerRadius: 12)
                }
            }
        }
    }

    /// How far [episode] got, when it's the show's part-watched one (the progress keeps one per show).
    private func partWatched(_ meta: MetaDetail, _ episode: EpisodeSummary) -> Double? {
        guard let entry = store.continueWatching.first(where: { $0.contentId == meta.id && $0.videoId == episode.id }),
              !entry.upNext, entry.fraction > 0 else { return nil }
        return entry.fraction
    }

    /// Marks here, on the website and on Trakt; the page shows the new marks at once.
    private func setWatched(_ meta: MetaDetail, videoIds: [String], watched: Bool) {
        if let updated = store.kit.setWatched(contentId: meta.id, videoIds: videoIds, watched: watched) {
            self.meta = updated
        }
        store.refreshProgress()
    }

    private func watchlist(_ meta: MetaDetail, service: ListService, on: Bool) async {
        traktError = nil
        do {
            switch service {
            case .fetch: fetchMembership = try await store.kit.watchlistOnFetch(meta, on: on)
            case .trakt: membership = try await store.kit.watchlistOnTrakt(meta, on: on)
            case .mdblist: mdbListMembership = try await store.kit.watchlistOnMdbList(meta, on: on)
            }
        } catch is CancellationError {
            return
        } catch {
            traktError = error.localizedDescription
        }
    }

    /// Trakt's part of the page: where it is (when connected), More like this and comments.
    /// Each fails quietly: the rest of the page doesn't depend on it.
    private func loadTrakt(_ meta: MetaDetail) async {
        // More like this from the profile's chosen source; TMDB's needs no IMDb id.
        related = (try? await store.kit.loadMoreLikeThis(meta)) ?? []
        collection = try? await store.kit.loadTitleCollection(id: meta.id)
        guard meta.imdbId != nil else { return }
        if store.traktConnected {
            membership = try? await store.kit.loadTraktMembership(id: meta.id)
        }
        if store.simklConnected {
            simklPlacement = try? await store.kit.loadSimklPlacement(meta)
        }
        comments = (try? await store.kit.loadTraktComments(meta)) ?? []
    }

    /// The profile's rating for the Rate button; fails quietly (the button says Rate).
    private func loadRating(_ meta: MetaDetail) async {
        guard !store.isSimple, !store.kit.ratingProviders.isEmpty, meta.imdbId != nil else { return }
        if let read = try? await store.kit.loadTitleRating(type: meta.type, id: meta.id) {
            userRating = Int(read.rating)
        }
    }

    private func load() async {
        error = nil
        do {
            let loaded = try await store.kit.loadMeta(type: type, id: id)
            meta = loaded
            trailerIds = loaded.trailerIds
            Task {
                // Fails quietly: the addon's trailers stay.
                if let ids = try? await store.kit.loadTrailerIds(contentId: loaded.id) { trailerIds = ids }
            }
            Task { await loadTrakt(loaded) }
            Task { await loadRating(loaded) }
            if loaded.isSeries, store.kit.episodeRatingsAvailable {
                // Fails quietly: no Ratings section.
                Task { episodeRatings = (try? await store.kit.loadEpisodeRatings(loaded)) ?? [] }
            }
            if store.isPaired {
                // Fails quietly, as Trakt's: the page doesn't depend on it.
                Task { fetchMembership = try? await store.kit.loadFetchMembership(loaded) }
            }
            localMembership = store.kit.usesLocalLists() ? store.kit.localListMembership(type: loaded.type, id: loaded.id) : nil
            if store.mdbListConnected, loaded.imdbId != nil {
                // Fails quietly, as Trakt's: the page doesn't depend on it.
                Task { mdbListMembership = try? await store.kit.loadMdbListMembership(loaded) }
            }
            Task { ratings = (try? await store.kit.loadRatings(loaded)) ?? [] }
            await pickShuffled(again: true)
            // Open on the season Continue Watching is in.
            if let progress = watchingEntry(loaded.id),
               let index = loaded.seasons.firstIndex(where: { $0.number == progress.season }) {
                season = index
            }
            if playOnLoad, !autoStarted {
                autoStarted = true
                start(loaded)
            }
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// A comment opened in full.
private struct CommentItem: Identifiable {
    let comment: TraktCommentSummary
    var id: ObjectIdentifier { ObjectIdentifier(comment) }
}

private struct CommentSheet: View {
    let comment: TraktCommentSummary

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Text(comment.author).font(.title2.bold())
                Text([comment.date, comment.rating > 0 ? "\(comment.rating)/10" : nil, comment.review ? tr("Review") : nil]
                    .compactMap { $0 }.joined(separator: " · "))
                    .foregroundStyle(.secondary)
                Text(comment.text)
            }
            .frame(maxWidth: 1200, alignment: .leading)
            .padding(80)
        }
    }
}

/// A service whose watchlist and lists a title page shows.
enum ListService: String, Identifiable {
    case fetch, trakt, mdblist

    var id: String { rawValue }

    var name: String {
        switch self {
        case .fetch: "Fetch"
        case .trakt: "Trakt"
        case .mdblist: "MDBList"
        }
    }
}

/// Moves the title between Simkl's lists, or takes it off them (Simkl clears its watched history
/// and rating with it, so that's asked first), as the Android TV app's list choice does.
private struct SimklSheet: View {
    let name: String
    @State var placement: SimklPlacement
    let move: (String) async throws -> SimklPlacement
    let changed: (SimklPlacement) -> Void

    @State private var error: String?
    @State private var busy = false
    @State private var confirmingRemoval = false

    var body: some View {
        NavigationStack {
            List {
                if placement.status == "completed" {
                    Text(tr(placement.name)).foregroundStyle(.secondary)
                }
                ForEach(placement.choices, id: \.status) { choice in
                    TickRow(on: choice.selected) {
                        Task { await apply(choice.status) }
                    } content: {
                        Text(tr(choice.name))
                    }
                    .disabled(busy || choice.selected)
                }
                if !placement.status.isEmpty {
                    Button(role: .destructive) {
                        confirmingRemoval = true
                    } label: {
                        Text(tr("Remove from %@", "Simkl"))
                    }
                    .disabled(busy)
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                        .announced(error)
                }
            }
            .navigationTitle(Text(verbatim: "Simkl"))
            .alert(tr("Remove from %@?", "Simkl"), isPresented: $confirmingRemoval) {
                Button(tr("Remove"), role: .destructive) { Task { await apply("") } }
                Button(tr("Cancel"), role: .cancel) {}
            } message: {
                Text(tr("Removing “%@” from %@ will also clear its %@ there. This can’t be undone.", name, "Simkl", tr("watched history and rating")))
            }
        }
    }

    private func apply(_ status: String) async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            placement = try await move(status)
            changed(placement)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// Puts the title on or off each of the profile's lists on a service.
private struct ListsSheet: View {
    let title: String
    @State var membership: ListMembership
    /// Puts the title on [list] or takes it off, and says where it is now.
    let apply: (ListChoice) async throws -> ListMembership
    let changed: (ListMembership) -> Void

    @State private var error: String?
    @State private var busy = false

    var body: some View {
        NavigationStack {
            List {
                ForEach(membership.lists, id: \.id) { list in
                    TickRow(on: list.contains) {
                        Task { await toggle(list) }
                    } content: {
                        Text(list.name)
                    }
                    .disabled(busy)
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                        .announced(error)
                }
            }
            .navigationTitle(title)
        }
    }

    private func toggle(_ list: ListChoice) async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            membership = try await apply(list)
            changed(membership)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// Where the title page's title is in its scroll view, to tell when the page is scrolled down.
private struct TitleOffsetKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

private extension View {
    /// Ties [focus] to this button when it's the page's first.
    @ViewBuilder
    func firstButton(_ first: Bool, _ focus: FocusState<Bool>.Binding) -> some View {
        if first { focused(focus) } else { self }
    }
}

/// A shuffled episode to open the sources of.
struct ShuffleTarget: Hashable {
    let meta: MetaDetail
    let episode: EpisodeSummary

    var title: String { "\(meta.name) · S\(episode.season) E\(episode.episode) · \(episode.title)" }
}

/// Shuffle, as the Android TV's: which episodes to shuffle (those not watched yet, or all),
/// the episode it picked, another pick, and playing it, which keeps shuffle on for the show.
private struct ShuffleSheet: View {
    let meta: MetaDetail
    let settings: ShuffleSummary
    let play: (EpisodeSummary, Bool) -> Void
    let stop: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var includeWatched: Bool
    @State private var pick: ShufflePick?
    @State private var error: String?

    init(meta: MetaDetail, settings: ShuffleSummary, play: @escaping (EpisodeSummary, Bool) -> Void, stop: @escaping () -> Void) {
        self.meta = meta
        self.settings = settings
        self.play = play
        self.stop = stop
        _includeWatched = State(initialValue: settings.includeWatched)
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    choice(tr("Unwatched episodes"), count: pick?.unwatched, all: false)
                    choice(tr("All episodes"), count: pick?.all, all: true)
                } header: {
                    Text("Choose which episodes to shuffle.")
                }
                if let pick {
                    if let episode = pick.episode {
                        Section {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(verbatim: "S\(episode.season) E\(episode.episode) · \(episode.title)").font(.headline)
                                if let overview = episode.overview {
                                    Text(verbatim: overview).font(.caption).foregroundStyle(.secondary).lineLimit(4)
                                }
                            }
                            Button("Play episode") {
                                play(episode, includeWatched)
                                dismiss()
                            }
                            Button("Shuffle again") { Task { await load(again: true) } }
                                .disabled((includeWatched ? pick.all : pick.unwatched) <= 1)
                        } header: {
                            Text("Your episode")
                        }
                    } else {
                        Text(includeWatched || pick.all == 0
                            ? tr("No episodes are available to shuffle.")
                            : tr("You have watched every episode. Choose All episodes to watch again."))
                            .foregroundStyle(.secondary)
                    }
                } else if error == nil {
                    ProgressView()
                }
                if settings.enabled {
                    Button("Stop shuffle", role: .destructive) {
                        stop()
                        dismiss()
                    }
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                        .announced(error)
                }
            }
            .navigationTitle(Text("Shuffle"))
        }
        .task { await load(again: false) }
    }

    private func choice(_ label: String, count: Int32?, all: Bool) -> some View {
        Button {
            guard includeWatched != all else { return }
            includeWatched = all
            Task { await load(again: false) }
        } label: {
            HStack {
                Text(verbatim: label)
                Spacer()
                if let count { Text(verbatim: "\(count)").foregroundStyle(.secondary) }
                if includeWatched == all { Tick() }
            }
        }
        .chosen(includeWatched == all)
    }

    private func load(again: Bool) async {
        error = nil
        do {
            pick = try await store.kit.loadShufflePick(type: meta.type, id: meta.id, includeWatched: includeWatched, again: again)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// When the title page asks the addons what Play would start, as the Android TV's
/// `BestMatchPreviewLookup` decides it. Each search tells every addon which title is open and can
/// cost debrid requests, so a page only passed through never asks: a pick saved in the last day
/// shows at once, and otherwise the search waits for a long stay on the page or for Play to keep focus.
final class BestMatchPreviewLookup: ObservableObject {
    @Published private(set) var preview: BestMatchPreviewSummary?

    private var kit: FetchKit?
    private var type: String?
    private var contentId: String?
    private var videoId: String?
    private var hasSaved = false
    private var dwell: Task<Void, Never>?
    private var hold: Task<Void, Never>?
    private var search: FetchShared.FetchRequest?
    private var playFocused = false

    /// The video Play starts changed, or the page opened: start over for it.
    func show(kit: FetchKit, type: String, contentId: String, videoId: String) {
        guard videoId != self.videoId || type != self.type else { return }
        cancelAll()
        self.kit = kit
        self.type = type
        self.contentId = contentId
        self.videoId = videoId
        if preview?.videoId != videoId { preview = nil }
        guard kit.bestMatchPreviewEnabled else { return }
        if let saved = kit.cachedBestMatchPreview(type: type, contentId: contentId, videoId: videoId) {
            preview = saved
            hasSaved = true
            return
        }
        dwell = after(ms: kit.bestMatchPreviewDwellMs, for: videoId)
        if playFocused { hold = after(ms: kit.bestMatchPreviewPlayHoldMs, for: videoId) }
    }

    /// Play holding focus for a moment is a sign the viewer means to play, so it asks then.
    func playFocusChanged(_ focused: Bool) {
        guard focused != playFocused else { return }
        playFocused = focused
        hold?.cancel()
        hold = nil
        if focused, let kit, let videoId, !hasSaved, search == nil, kit.bestMatchPreviewEnabled {
            hold = after(ms: kit.bestMatchPreviewPlayHoldMs, for: videoId)
        }
    }

    /// The page left the screen. A search that hasn't started is dropped, so a page kept behind
    /// another never asks; one already asking finishes. Coming back waits again.
    func pause() {
        playFocused = false
        hold?.cancel()
        hold = nil
        let waiting = dwell != nil
        dwell?.cancel()
        dwell = nil
        if waiting && search == nil { videoId = nil }
    }

    private func after(ms: Int64, for videoId: String) -> Task<Void, Never> {
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(ms) * 1_000_000)
            guard !Task.isCancelled else { return }
            self?.startSearch(for: videoId)
        }
    }

    /// Whichever of the stay and the hold ends first asks; the other finds it started.
    private func startSearch(for videoId: String) {
        guard let kit, let type, let contentId, videoId == self.videoId, !hasSaved, search == nil else { return }
        dwell?.cancel()
        dwell = nil
        hold?.cancel()
        hold = nil
        search = kit.previewBestMatch(
            type: type,
            contentId: contentId,
            videoId: videoId,
            onUpdate: { [weak self] update in
                guard let self, update.videoId == self.videoId else { return }
                self.preview = update
            },
            onDone: {}
        )
    }

    private func cancelAll() {
        dwell?.cancel()
        dwell = nil
        hold?.cancel()
        hold = nil
        search?.cancel()
        search = nil
        hasSaved = false
    }

    deinit {
        dwell?.cancel()
        hold?.cancel()
        search?.cancel()
    }
}

/// What "Mark as watched on…" marks: a movie (no video ids), an episode or a season's.
private struct WatchedOnTarget: Identifiable {
    let videoIds: [String]
    /// The video whose release date "Release date" uses (the movie's own id for a movie).
    let videoId: String
    /// A season: each episode is logged as it aired.
    var wholeSeason = false
    let title: String
    var id: String { videoId }
}

/// "Mark as watched on…", as the Android TV's dialog: the release date, a day picked (Left and
/// Right change a value), or an unknown date. Logged here, on the website, Trakt and Simkl.
private struct WatchedOnSheet: View {
    let target: WatchedOnTarget
    let hasReleaseDate: Bool
    let mark: (String, String?) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var picking = false
    @State private var day = Calendar.current.startOfDay(for: Date())

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            Text(verbatim: target.title).font(.title2.bold())
            Text(picking ? tr("Left and right change a value") : tr("Logs the watch on a date instead of today"))
                .foregroundStyle(.secondary)
            if picking {
                stepper(tr("Day"), .day, Self.dayFormat)
                stepper(tr("Month"), .month, Self.monthFormat)
                stepper(tr("Year"), .year, Self.yearFormat)
                Button(tr("Log watch")) { done(WatchedOnChoice.shared.DAY, Self.isoDay.string(from: day)) }
            } else {
                Button(releaseLabel) { done(WatchedOnChoice.shared.RELEASE, nil) }
                    .disabled(!hasReleaseDate)
                Button(tr("Pick a date")) { picking = true }
                Button(tr("Unknown date")) { done(WatchedOnChoice.shared.UNKNOWN, nil) }
            }
        }
        .padding(80)
        .frame(maxWidth: 1000)
    }

    private var releaseLabel: String {
        guard hasReleaseDate else { return tr("No release date") }
        return target.wholeSeason ? tr("Release dates (each episode as it aired)") : tr("Release date")
    }

    /// One part of the date, changed with Left and Right; never past today.
    private func stepper(_ label: String, _ unit: Calendar.Component, _ format: DateFormatter) -> some View {
        // Each arrow says what it changes and, once pressed, what that now is.
        let value = Text(verbatim: format.string(from: day))
        return HStack(spacing: 30) {
            Text(verbatim: label).frame(width: 200, alignment: .leading)
            Button { move(unit, by: -1) } label: { Image(systemName: "chevron.left") }
                .accessibilityLabel(Text(verbatim: tr("Decrease %@", label)))
                .accessibilityValue(value)
            value.font(.headline).frame(width: 260)
            Button { move(unit, by: 1) } label: { Image(systemName: "chevron.right") }
                .accessibilityLabel(Text(verbatim: tr("Increase %@", label)))
                .accessibilityValue(value)
        }
    }

    private func move(_ unit: Calendar.Component, by step: Int) {
        guard let moved = Calendar.current.date(byAdding: unit, value: step, to: day) else { return }
        day = min(moved, Calendar.current.startOfDay(for: Date()))
    }

    private func done(_ choice: String, _ picked: String?) {
        mark(choice, picked)
        dismiss()
    }

    private static func formatter(_ template: String) -> DateFormatter {
        let format = DateFormatter()
        format.setLocalizedDateFormatFromTemplate(template)
        return format
    }

    private static let dayFormat = formatter("d")
    private static let monthFormat = formatter("MMMM")
    private static let yearFormat = formatter("y")
    private static let isoDay: DateFormatter = {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = "yyyy-MM-dd"
        return format
    }()
}

/// An episode whose comments are open.
private struct EpisodeItem: Identifiable {
    let episode: EpisodeSummary
    var id: String { episode.id }
}

/// Trakt's most liked comments on one episode, as the Android TV's "Open episode comments".
private struct EpisodeCommentsSheet: View {
    let meta: MetaDetail
    let episode: EpisodeSummary
    @EnvironmentObject private var store: AddonStore
    @State private var comments: [TraktCommentSummary]?
    @State private var open: TraktCommentSummary?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                Text(verbatim: "\(meta.name) · S\(episode.season) E\(episode.episode)").font(.title2.bold())
                if let comments {
                    if comments.isEmpty {
                        Text(tr("No comments")).foregroundStyle(.secondary)
                    }
                    ForEach(Array(comments.enumerated()), id: \.offset) { _, comment in
                        Button { open = comment } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(verbatim: comment.author).font(.headline)
                                Text(comment.spoiler ? tr("Contains spoilers. Open to read.") : comment.text)
                                    .font(.callout).lineLimit(3)
                                    .foregroundStyle(comment.spoiler ? .secondary : .primary)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                } else {
                    ProgressView()
                }
            }
            .padding(80)
        }
        .task {
            comments = (try? await store.kit.loadEpisodeComments(meta, season: Int(episode.season), episode: Int(episode.episode))) ?? []
        }
        .sheet(item: Binding(get: { open.map(CommentItem.init) }, set: { open = $0?.comment })) { item in
            CommentSheet(comment: item.comment)
        }
    }
}

private extension Color {
    /// `0xAARRGGBB`, as the kit gives the rating chips' colours.
    init(argb: Int64) {
        let value = UInt32(truncatingIfNeeded: argb)
        self.init(
            .sRGB,
            red: Double((value >> 16) & 0xFF) / 255,
            green: Double((value >> 8) & 0xFF) / 255,
            blue: Double(value & 0xFF) / 255,
            opacity: Double((value >> 24) & 0xFF) / 255
        )
    }
}
