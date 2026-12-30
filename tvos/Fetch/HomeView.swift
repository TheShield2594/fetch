import AVFoundation
import FetchShared
import SwiftUI

/// Continue Watching, the profile's Trakt and MDBList watchlists and lists when they are
/// connected, "Recently added" from its media servers, then a row for each catalog of the
/// installed addons. Above them, with more than one kind of title on Home, the Android TV's
/// filter: All · Movies · Shows (· Anime). A Simple profile's Home is Continue Watching and its
/// Watchlist, on bigger cards, and nothing else, as on the Android TV.
struct HomeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var rows: [CatalogRow] = []
    @State private var traktRows: [CatalogRow] = []
    @State private var mdbListRows: [CatalogRow] = []
    @State private var serverRows: [CatalogRow] = []
    @State private var collections: [CollectionSummary] = []
    @State private var suggestionRows: [SuggestionRow] = []
    @State private var error: String?
    @State private var loading = false
    /// Home's filter, a `HomeFilter` name.
    @State private var filter = HomeFilter.shared.ALL
    /// The title the hero shows: the focused card's.
    @State private var hero: HeroTitle?
    /// [hero] as its card gave it, before its page filled it in.
    @State private var heroCard: HeroTitle?
    /// The focused card's trailer behind the hero, when the profile turns it on.
    @StateObject private var heroTrailer = HeroTrailerPlayer()
    /// Home's tab is on screen (and, with [path] empty, Home itself): a hero trailer never plays behind another page.
    @State private var onScreen = false
    /// The viewer moved along the Spotlight since coming to Home: it no longer moves by itself.
    @State private var spotlightMoved = false
    /// The card that has focus now, by its hero key; the hero keeps its title after focus leaves
    /// the cards, but its trailer stops.
    @State private var focusedKey: String?
    /// The focused catalog landscape card's title and row: with the trailer set to play in the
    /// card (`EXPANDED_CARD`), the one whose trailer may play there (a title can be in two rows).
    @State private var focusedCard: HeroTitle?
    @State private var focusedCardRow: String?
    /// Watchlist movies whose Best match starts at once (the Android TV's Ready tonight row).
    @State private var readyTonight: [MetaSummary] = []
    /// The videos whose Best match starts at once, for the dot on Continue Watching.
    @State private var readyKeys: Set<String> = []
    /// A Simple profile's Watchlist row, and whether it has been read.
    @State private var simpleWatchlist: [MetaSummary] = []
    @State private var simpleWatchlistLoaded = false
    /// Goes up with each Watchlist read; only the newest one's answer is kept.
    @State private var simpleWatchlistRead = 0
    /// A Continue Watching card just removed, held back for a few seconds so it can be undone, as
    /// the Android TV's undo banner (ContinueWatchingUndo): its card is gone at once, the removal
    /// happens when the time is up, another card is removed, or Home goes.
    @State private var pendingRemoval: ProgressSummary?
    /// Home's built-in Watchlist row (the Android TV's `builtin_watchlist`), on a Home that isn't Simple.
    @State private var builtInWatchlist: [MetaSummary] = []
    /// Home's built-in Live now row (the Android TV's `builtin_live_now`): games on now on Live TV's channels.
    @State private var liveNow: LiveNowSummary?
    /// Bumped when a row is turned into a Top 10 chart or back, so Home draws it again.
    @State private var chartsVersion = 0
    /// Pinning a row couldn't be saved.
    @State private var pinFailed = false
    @State private var removalTimer: Task<Void, Never>?

    /// How long Remove can be undone (the Android TV's `CW_REMOVAL_UNDO_WINDOW_MS`); longer with VoiceOver.
    private static let undoWindowSeconds = 6

    /// The Android TV's `SIMPLE_HOME_CARD_SCALE` (1.4) on the usual 220-point card.
    private static let simpleCardWidth: CGFloat = 308

    var body: some View {
        NavigationStack(path: $path) {
            let showsHero: Bool = store.kit.showsHomeHero
            VStack(alignment: .leading, spacing: 0) {
                if showsHero {
                    heroText
                }
                if store.isSimple {
                    simpleRowsView
                } else {
                    rowsView
                }
            }
            .background {
                if showsHero {
                    HeroBackdrop(title: hero ?? firstTitle, trailer: store.kit.heroTrailer.inCard ? nil : heroTrailer.player, fullScreen: store.kit.heroFullScreenBackdrop)
                }
            }
            .fetchRoutes($path)
        }
        .onAppear(perform: openRequested)
        .onChange(of: store.openRequest) { _, _ in openRequested() }
        .task(id: "\(store.addonsVersion)-\(store.filterRowsVersion)-\(store.layoutVersion)") { await load() }
        .alert(tr("Couldn't save the queue. Try again."), isPresented: $store.queueSaveFailed) {
            Button("OK") {}
        }
        .alert(tr("Couldn't remove it from Continue Watching. Try again."), isPresented: $store.hideFailed) {
            Button("OK") {}
        }
        .modifier(LiveTvOffer(ready: onScreen && path.isEmpty && !loading))
        .alert(tr("Couldn’t save. Try again."), isPresented: $pinFailed) {
            Button("OK") {}
        }
        // A card with no backdrop or plot in its catalog: the title's page fills the hero in,
        // once focus has rested on it a moment.
        .task(id: "\(hero?.key ?? "")-\(store.tmdbKey)") { await fillHero() }
        .onChange(of: store.tmdbKey) { old, _ in
            guard !old.isEmpty else { return }
            // Read again from the card as it is now, so TMDB's details go when it's switched off.
            // A Continue Watching card is built again: the one shown may hold TMDB's name and art.
            guard let original = heroCard, original.key == hero?.key else { return }
            if original.isProgress {
                let fresh = store.continueWatching.lazy.map { HeroTitle($0) }.first { $0.key == original.key }
                hero = fresh ?? original
                heroCard = hero
            } else {
                hero = original
            }
        }
        // Only for a card focus rests on (not the title shown before any has focus), and only
        // while Home is on screen; a move, or leaving Home, stops it.
        // Again when a sync turns the setting on or off; a mute change applies to what plays.
        .task(id: "\(trailerTitle?.key ?? "")-\(store.currentSlot)-\(store.kit.heroTrailer.enabled)-\(store.kit.heroTrailer.inCard)") {
            await heroTrailer.rest(on: trailerTitle, kit: store.kit)
        }
        .onChange(of: store.kit.heroTrailer.muted) { _, muted in heroTrailer.setMuted(muted) }
        .onDisappear {
            onScreen = false
            heroTrailer.stop()
            commitRemoval()
        }
        .onVoiceOverStart { heroTrailer.stop() }
        .task(id: "\(store.currentSlot)-\(store.isSimple)-\(store.resumeCount)-\(store.traktConnected)-\(store.mdbListConnected)") {
            await loadSimpleWatchlist()
        }
        .task(id: store.traktConnected) { await loadTrakt() }
        .task(id: "\(store.currentSlot)-\(store.isSimple)-\(store.resumeCount)-\(store.traktConnected)-\(store.mdbListConnected)-\(store.isPaired)") {
            await loadBuiltInWatchlist()
        }
        .task(id: store.mdbListConnected) { await loadMdbList() }
        .task(id: "\(store.mediaServersVersion)-\(store.filterRowsVersion)") { await loadServers() }
        // The website doesn't version collections for the sync, so they're read again on resume too.
        .task(id: "\(store.addonsVersion)-\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)-\(store.collectionsVersion)") { await loadCollections() }
        // Again when a title is finished (Continue Watching changes with it) and on resume, for the
        // website's TMDB settings.
        .task(id: "\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)-\(store.continueWatching.map(\.contentId).joined(separator: ","))") {
            await loadSuggestions()
        }
        // Ready tonight and the ready dot, again when Continue Watching or the profile changes.
        .task(id: "\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)-\(store.continueWatching.map(\.videoId).joined(separator: ","))") {
            await refreshReady()
        }
        // The profile's filter, read again as another device may have changed it on the website.
        .task(id: "\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)") { filter = store.kit.homeFilter() }
        .onChange(of: store.isPaired) { _, paired in
            // A folder open from the website's collections closes with the sign-out.
            if !paired { path = NavigationPath() }
        }
        // A Continue Watching card read again (a new shuffle pick): the hero showing it follows.
        .onChange(of: store.continueWatching.map { "\($0.contentId)|\($0.videoId)|\($0.shufflePick)" }) { _, _ in
            guard let shown = hero, shown.isProgress,
                  let item = store.continueWatching.first(where: { $0.contentId == shown.id }) else { return }
            hero?.refresh(from: item)
        }
        // Home asked for itself (a Simple profile back from the player): nothing stays open over it.
        .onChange(of: store.homeRequests) { _, _ in path = NavigationPath() }
        .onAppear {
            onScreen = true
            spotlightMoved = false
            // A new visit: a shuffling show's card picks another episode, as on the Android TV.
            store.kit.beginShuffleHomeVisit()
            store.refreshProgress()
            // A title added on its page shows here on the way back (the kit keeps what it read).
            Task { await loadTrakt() }
            Task { await loadMdbList() }
            // And on a Simple Home, in its Watchlist row (a failed read keeps the row as it was).
            if store.isSimple { Task { await loadSimpleWatchlist() } }
        }
    }

    /// The hero's words, in a band of their own so the rows don't move as they change.
    @ViewBuilder
    private var heroText: some View {
        ZStack(alignment: .bottomLeading) {
            if let shown = hero ?? firstTitle {
                HeroText(title: shown)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 300, maxHeight: 300, alignment: .bottomLeading)
        .padding(.horizontal, 60)
        .padding(.bottom, 10)
        .animation(.easeInOut(duration: 0.3), value: hero?.key)
    }

    /// Continue Watching as Home shows it: none with the profile's Continue Watching turned off,
    /// and without a card whose removal can still be undone.
    private var watching: [ProgressSummary] {
        store.layout.continueWatching ? store.continueWatching.filter { $0.contentId != pendingRemoval?.contentId } : []
    }

    /// The Upcoming row's episodes (with the profile's Continue Watching order set to a separate row).
    private var upcomingShown: [ProgressSummary] {
        store.layout.continueWatching ? store.upcoming.filter { $0.contentId != pendingRemoval?.contentId } : []
    }

    /// Removes [item] from Continue Watching after the undo window (committing one already waiting).
    private func remove(_ item: ProgressSummary) {
        commitRemoval()
        pendingRemoval = item
        let seconds = PlayerSpeech.linger(Self.undoWindowSeconds)
        removalTimer = Task { @MainActor in
            // Said from here, not the banner: it may be scrolled out of sight. A moment later, or
            // focus coming back from the closed menu would cut it off.
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            PlayerSpeech.announce(removedText(item) + ". " + tr("Undo"))
            try? await Task.sleep(nanoseconds: UInt64(seconds - 1) * 1_000_000_000)
            guard !Task.isCancelled else { return }
            commitRemoval()
        }
    }

    /// The removal waiting for its undo window happens now.
    private func commitRemoval() {
        removalTimer?.cancel()
        removalTimer = nil
        guard let item = pendingRemoval else { return }
        pendingRemoval = nil
        store.hide(item)
    }

    /// Undo: the card comes back where it was; nothing was removed.
    private func undoRemoval() {
        removalTimer?.cancel()
        removalTimer = nil
        pendingRemoval = nil
    }

    private func removedText(_ item: ProgressSummary) -> String {
        item.name.isEmpty ? tr("Removed from Continue Watching") : tr("Removed %@", item.name)
    }

    /// "Removed Title" with Undo, while a removal can be undone.
    @ViewBuilder
    private var undoBanner: some View {
        if let pending = pendingRemoval {
            HStack(spacing: 30) {
                Text(removedText(pending))
                    .font(.headline)
                Button(tr("Undo"), action: undoRemoval)
            }
            .padding(.vertical, 10)
        }
    }

    /// Before any card has focus: Continue Watching's first title, else the Spotlight's, else the first row's.
    private var firstTitle: HeroTitle? {
        if let item = watching.first { return HeroTitle(item) }
        if let meta = store.kit.spotlight(rows: allRows).first ?? allRows.first?.items.first { return HeroTitle(meta) }
        return nil
    }

    /// The title whose trailer may play while Home is on screen: the hero's while a card showing
    /// it has focus, or, with the trailer in the card, the focused catalog landscape card's.
    private var trailerTitle: HeroTitle? {
        guard onScreen, path.isEmpty else { return nil }
        if store.kit.heroTrailer.inCard {
            guard let focusedCard, focusedCard.key == focusedKey else { return nil }
            return focusedCard
        }
        guard let hero, hero.key == focusedKey else { return nil }
        return hero
    }

    /// The trailer for [meta]'s landscape card in [row], once it plays there (the Android TV's expanded card).
    private func cardTrailer(_ meta: MetaSummary, in row: CatalogSummary) -> AVPlayer? {
        guard store.kit.heroTrailer.inCard, focusedCardRow == rowKey(row), trailerTitle?.key == HeroTitle(meta).key else { return nil }
        return heroTrailer.player
    }

    /// Focus left a card: its trailer stops, unless another card already took focus.
    private func unfocus(_ title: HeroTitle) {
        if focusedKey == title.key { focusedKey = nil }
    }

    /// A catalog row's identity across reloads: its addon, type and catalog id.
    private func rowKey(_ catalog: CatalogSummary) -> String {
        "\(catalog.addonId)|\(catalog.type)|\(catalog.id)"
    }

    /// Focus came to a card; [cardRow] is its row when it is a catalog row's landscape card, which
    /// can play the trailer itself.
    private func show(_ title: HeroTitle, cardRow: CatalogSummary? = nil) {
        focusedKey = title.key
        focusedCard = cardRow == nil ? nil : title
        focusedCardRow = cardRow.map(rowKey)
        guard store.kit.showsHomeHero, hero?.key != title.key else { return }
        hero = title
        heroCard = title
    }

    /// The title's page fills in what its card lacks (the age rating, art, plot) and, when the
    /// profile shows them on the hero, MDBList's ratings.
    private func fillHero() async {
        guard let shown = hero, !shown.filled else { return }
        try? await Task.sleep(nanoseconds: 400_000_000)
        guard !Task.isCancelled, let meta = try? await store.kit.loadHomeMeta(type: shown.type, id: shown.id) else { return }
        guard hero?.key == shown.key else { return }
        hero?.fill(from: meta)
        guard store.kit.mdbListRatingsOnHero, let ratings = try? await store.kit.loadRatings(meta),
              !Task.isCancelled, hero?.key == shown.key else { return }
        hero?.ratings = ratings.map { HeroRating(label: $0.label, text: $0.text) }
    }

    /// Home's rows, under the hero when it shows.
    private var rowsView: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 40) {
                let approved: [MetaSummary] = store.kit.approvedTitles()
                let filters: [String] = availableFilters(approved: approved)
                let shown: String = filters.contains(filter) ? filter : HomeFilter.shared.ALL
                if !filters.isEmpty {
                    filterPicker(filters, shown: shown)
                }
                // With Continue Watching empty, the Spotlight leads, as on the Android TV.
                spotlightRow(shown: shown)
                undoBanner
                continueWatchingRow(shown: shown)
                upcomingRow(shown: shown)
                readyTonightRow(shown: shown)
                approvedRows(approved, shown: shown)
                // The built-in rows, the catalogs and the folders as the profile's Home layout and
                // pins arrange them.
                ForEach(sections(shown), id: \.key) { section in
                    sectionView(section, shown: shown)
                }
                statusMessage
            }
            .padding(.horizontal, 60)
        }
        .task(id: "\(onScreen)-\(store.currentSlot)-\(store.liveTvEnabled)-\(store.addonsVersion)-\(store.liveTvServersVersion)-\(store.layoutVersion)") {
            await loadLiveNow()
        }
    }

    /// Home's rows in order. Channels, folders and YouTube aren't movies or shows, so they show
    /// under All only, as on the Android TV.
    private func sections(_ shown: String) -> [HomeSection] {
        let folders: [CollectionSummary] = shown == HomeFilter.shared.ALL ? collections : []
        return store.kit.homeSections(rows: shownRows(shown), collections: folders)
    }

    @ViewBuilder
    private func sectionView(_ section: HomeSection, shown: String) -> some View {
        if let row = section.row {
            catalogRow(row)
        } else if let collection = section.collection {
            CollectionRow(collection: collection)
        } else if section.key == HomeSectionKeys.shared.LIVE_NOW {
            if shown == HomeFilter.shared.ALL, let liveNow, !liveNow.games.isEmpty {
                LiveNowRow(now: liveNow, open: openLive) { league in
                    if store.kit.setLiveTvLeague(league: league) { Task { await readLiveNow() } }
                }
            }
        } else if section.key == HomeSectionKeys.shared.WATCHLIST {
            builtInWatchlistRow(shown: shown)
        } else if section.key == HomeSectionKeys.shared.NEW_EPISODES {
            newEpisodesRow(shown: shown)
        } else {
            // The profile's newest YouTube subscription videos, when turned on in Settings › YouTube.
            if shown == HomeFilter.shared.ALL {
                YouTubeHomeRow()
            }
            // "Because you watched": TMDB's picks for the last titles finished, each with why.
            suggestionRowsView(shown: shown)
        }
    }

    /// Live now, looked at each minute while Home is on screen: a game that ended leaves, and the
    /// kit reads the guides again every few minutes. Quiet: what was found last stays.
    private func loadLiveNow() async {
        while onScreen, !Task.isCancelled {
            await readLiveNow()
            try? await Task.sleep(nanoseconds: 60_000_000_000)
        }
    }

    private func readLiveNow() async {
        if let loaded = try? await store.kit.loadLiveNow() { liveNow = loaded }
    }

    /// A game opens its channel as Live TV does, with its source's channels to step through.
    private func openLive(_ game: LiveSportsSummary) {
        guard let meta = store.kit.liveChannelPage(channelKey: game.channel.key) else { return }
        store.liveLineup = store.kit.liveNowLineup(channelKey: game.channel.key)
        path.append(Route.sources(meta, videoId: game.channel.videoId, title: game.channel.name))
    }

    /// A Simple profile's Home: Continue Watching and the Watchlist, whatever the profile's row
    /// order says, with no hero, filter, catalogs or collections.
    private var simpleRowsView: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 50) {
                undoBanner
                let simpleWatching = store.continueWatching.filter { $0.contentId != pendingRemoval?.contentId }
                if !simpleWatching.isEmpty {
                    PosterRow(title: tr("Continue Watching"), items: simpleWatching) { item in
                        PosterCard(name: item.name, poster: item.poster, fallback: item.posterFallback, caption: watchingCaption(item),
                                   progress: item.upNext ? nil : item.fraction, fixedWidth: Self.simpleCardWidth) {
                            openWatching(item)
                        }
                    }
                }
                if !simpleWatchlist.isEmpty {
                    PosterRow(title: tr("Watchlist"), items: simpleWatchlist) { meta in
                        PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo, fixedWidth: Self.simpleCardWidth) {
                            path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                        }
                    }
                }
                if store.continueWatching.isEmpty && simpleWatchlist.isEmpty && simpleWatchlistLoaded {
                    VStack(spacing: 20) {
                        Text("Nothing here yet").font(.title2.bold())
                        Text("What you start watching, and what you add to your Watchlist, shows here.")
                            .foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(80)
                }
            }
            .padding(.horizontal, 60)
            .padding(.top, 40)
        }
    }

    /// The Watchlist row fails quietly: what was read last stays, and "Nothing here yet" waits
    /// for a read that worked. A read that ends after a newer one started is dropped, so an older
    /// list never comes back over the one read after a title-page change.
    private func loadSimpleWatchlist() async {
        simpleWatchlistRead += 1
        let read = simpleWatchlistRead
        guard store.phase == .ready, store.isSimple else {
            simpleWatchlist = []
            simpleWatchlistLoaded = false
            return
        }
        guard let loaded = try? await store.kit.loadSimpleWatchlist(), read == simpleWatchlistRead else { return }
        simpleWatchlist = loaded
        simpleWatchlistLoaded = true
    }

    // MARK: - Sections (separate, so the body stays quick to type-check)

    private func filterPicker(_ filters: [String], shown: String) -> some View {
        Picker("Show on Home", selection: Binding(get: { shown }, set: choose)) {
            ForEach(filters, id: \.self) { name in
                Text(label(name)).tag(name)
            }
        }
        .pickerStyle(.segmented)
        .frame(maxWidth: 900)
    }

    /// Wide cards from the first catalog rows, while Continue Watching (under the filter) is empty.
    @ViewBuilder
    private func spotlightRow(shown: String) -> some View {
        let watchingAny: Bool = watching.contains { HomeFilter.shared.matches(filter: shown, type: $0.contentType) }
        let titles: [MetaSummary] = watchingAny ? [] : store.kit.spotlight(rows: shownRows(shown))
        if !titles.isEmpty {
            SpotlightRow(titles: titles, advanceMs: store.kit.spotlightAdvanceMs, moved: $spotlightMoved, focus: { show(HeroTitle($0)) }, unfocus: { unfocus(HeroTitle($0)) }) { meta in
                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
            }
        }
    }

    @ViewBuilder
    private func continueWatchingRow(shown: String) -> some View {
        let items: [ProgressSummary] = watching.filter { HomeFilter.shared.matches(filter: shown, type: $0.contentType) }
        if !items.isEmpty {
            PosterRow(title: tr("Continue Watching"), items: items) { item in
                watchingCard(item)
            }
        }
    }

    /// Next Up episodes not out yet, soonest first, in a row of their own, as the Android TV's
    /// Upcoming row (with the profile's Continue Watching order set to separate them).
    @ViewBuilder
    private func upcomingRow(shown: String) -> some View {
        let items: [ProgressSummary] = upcomingShown.filter { HomeFilter.shared.matches(filter: shown, type: $0.contentType) }
        if !items.isEmpty {
            PosterRow(title: tr("Upcoming"), items: items) { item in
                watchingCard(item)
            }
        }
    }

    /// One Continue Watching (or Upcoming) card, in the profile's card style.
    private func watchingCard(_ item: ProgressSummary) -> some View {
        // A show that shuffles plays a shuffled episode, as on the Android TV: Home's own pick
        // when its episodes are known (the card names it), else the one its page picks.
        let shuffled = item.shuffle && item.upNext
        return ContinueWatchingCard(
            item: item, layout: store.layout, caption: watchingCaption(item),
            ready: !shuffled && !item.upcoming && readyKeys.contains(store.kit.bestMatchKey(type: item.contentType, videoId: item.videoId)),
            onFocus: { show(HeroTitle(item)) }, onBlur: { unfocus(HeroTitle(item)) }
        ) {
            openWatching(item)
        }
        .contextMenu {
            // As the Android TV's Continue Watching options.
            Button(tr("Go to details")) {
                path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
            }
            // Only when the card would start a source by itself, as the Android TV offers it.
            if !store.isSimple, !item.upcoming, !(item.shuffle && item.upNext && !item.shufflePick),
               store.kit.autoPlayActive(contentId: item.contentId, videoId: item.videoId) {
                Button(tr("Play manually")) {
                    path.append(Route.playVideoManually(type: item.contentType, id: item.contentId, name: item.name, videoId: item.videoId))
                }
            }
            if !item.upcoming && !item.upNext && !(item.shuffle && item.upNext) {
                Button(tr("Start from beginning")) {
                    path.append(Route.playFromStart(type: item.contentType, id: item.contentId, name: item.name, videoId: item.videoId))
                }
            }
            // As on the Android TV: the episode (or movie) waits in the player's Queue.
            if !item.upcoming {
                Button("Add to queue") { store.addToQueue(item) }
            }
            Button("Remove from Continue Watching", role: .destructive) { remove(item) }
        }
    }

    /// A title a Top Shelf item asked for, on top of a fresh Home.
    private func openRequested() {
        guard let route = store.openRequest else { return }
        store.openRequest = nil
        path = NavigationPath()
        path.append(route)
    }

    /// A Continue Watching card plays its episode or movie from where it was stopped, as the
    /// Android TV's card goes straight to its sources (the title's page opens under them, for
    /// Back). A shuffling show's card without Home's own pick, and an episode not out yet, open
    /// the title's page, which picks or waits.
    private func openWatching(_ item: ProgressSummary) {
        if item.upcoming || (item.shuffle && item.upNext && !item.shufflePick) {
            path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
        } else {
            path.append(Route.playVideo(type: item.contentType, id: item.contentId, name: item.name, videoId: item.videoId))
        }
    }

    /// What a Continue Watching card says: Shuffle (with Home's pick when it has one), when a
    /// Next Up episode airs, or its label.
    private func watchingCaption(_ item: ProgressSummary) -> String {
        if item.shufflePick { return "\(tr("Shuffle")) · S\(item.season) E\(item.episode)" }
        if item.shuffle && item.upNext { return tr("Shuffle") }
        if item.upcoming, let airs = ReleaseDate.airs(item.airDate) {
            return [item.season > 0 ? "S\(item.season) E\(item.episode)" : nil, airs].compactMap { $0 }.joined(separator: " · ")
        }
        return item.label
    }

    /// Ready tonight: watchlist movies a stream is already found for, so they start at once.
    @ViewBuilder
    private func readyTonightRow(shown: String) -> some View {
        if !readyTonight.isEmpty && HomeFilter.shared.matches(filter: shown, type: "movie") {
            PosterRow(title: tr("Ready tonight"), items: readyTonight,
                      subtitle: tr("A stream is already found: these start instantly. The dot marks them elsewhere on Home.")) { meta in
                PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo, ready: true, onFocus: { show(HeroTitle(meta)) }, onBlur: { unfocus(HeroTitle(meta)) }) {
                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                }
                .posterActions(meta)
            }
        }
    }

    /// Reads what's ready, then (once Continue Watching has settled) asks the addons about a few
    /// titles in the background and reads again; every half hour after, so a pick past its day
    /// loses its dot. Stops when Home goes.
    private func refreshReady() async {
        await readReady(checkedForReady())
        try? await Task.sleep(nanoseconds: UInt64(store.kit.readyCheckSettleMs) * 1_000_000)
        while !Task.isCancelled {
            // Read on each pass: a Next Up episode that airs meanwhile is checked from then on.
            let watching = checkedForReady()
            if (try? await store.kit.runReadyCheck(continueWatching: watching)) == true, !Task.isCancelled {
                await readReady(watching)
            }
            try? await Task.sleep(nanoseconds: UInt64(store.kit.readyRefreshMs) * 1_000_000)
            guard !Task.isCancelled else { return }
            await readReady(checkedForReady())
        }
    }

    /// Continue Watching as the ready check reads it. A shuffling show's Next Up isn't the
    /// episode its page will play: not checked. Nor is a Next Up episode that hasn't aired: no
    /// addon has it yet.
    private func checkedForReady() -> [ProgressSummary] {
        store.continueWatching.filter { !($0.shuffle && $0.upNext) && !$0.upcoming }
    }

    /// What's ready now. When the watchlist can't be read, the row keeps only the movies still ready.
    private func readReady(_ watching: [ProgressSummary]) async {
        let keys = Set(store.kit.readyKeys())
        readyKeys = keys
        if let movies = try? await store.kit.loadReadyTonight(continueWatching: watching) {
            readyTonight = movies
        } else {
            readyTonight = readyTonight.filter { keys.contains(store.kit.bestMatchKey(type: "movie", videoId: $0.id)) }
        }
    }

    /// A kids profile's approved titles, from the website, as on the Android TV.
    @ViewBuilder
    private func approvedRows(_ approved: [MetaSummary], shown: String) -> some View {
        approvedRow(approved.filter { $0.type == "movie" }, type: "movie", title: tr("Movies for you"), shown: shown)
        approvedRow(approved.filter { $0.type != "movie" }, type: "series", title: tr("Shows for you"), shown: shown)
    }

    @ViewBuilder
    private func approvedRow(_ items: [MetaSummary], type: String, title: String, shown: String) -> some View {
        if !items.isEmpty && HomeFilter.shared.matches(filter: shown, type: type) {
            PosterRow(title: title, items: items) { meta in
                PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo) {
                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                }
            }
        }
    }

    /// One catalog's row, named as the profile has it ("Popular - Movie", "from Cinemeta" under
    /// it), on landscape cards with the profile's Landscape posters; an addon's suggestions offer
    /// Not interested.
    @ViewBuilder
    private func catalogRow(_ row: CatalogRow) -> some View {
        let suggests = rows.contains { $0.catalog == row.catalog }
        let landscape = store.layout.landscapePosters
        // A Top 10 chart (the Android TV's, #815): the first ten, each with its place beside it.
        let chart = isChart(row)
        let items: [MetaSummary] = chart ? Array(row.items.prefix(10)) : row.items
        let subtitle: String? = chart ? tr("Top 10") : row.addonName.map { tr("from %@", $0) }
        PosterRow(title: rowTitle(row), items: items, subtitle: subtitle) { meta in
            HStack(alignment: .bottom, spacing: 8) {
                if chart, let place = items.firstIndex(where: { $0.id == meta.id }) {
                    Text(verbatim: "\(place + 1)")
                        .font(.system(size: 110, weight: .heavy, design: .rounded))
                        .foregroundStyle(.white.opacity(0.85))
                        .accessibilityHidden(true)
                }
                catalogCard(meta, row: row, landscape: landscape, suggests: suggests)
            }
            .accessibilityElement(children: .contain)
        }
        // An addon catalog's or media server library's row: all of it, a page at
        // a time (Trakt's and MDBList's rows already hold their whole list). A chart has no more.
        if row.catalog.addonId != "trakt" && row.catalog.addonId != "mdblist" {
            if chart {
                Button(tr("Show as a plain row")) { setChart(row, false) }
                    .contextMenu { pinButton(row) }
            } else {
                NavigationLink(value: Route.catalog(row.catalog)) {
                    Text("View all")
                }
                // Hold Select for the Android TV's Customise Home choice, on an addon's catalog only.
                .contextMenu {
                    if canChart(row) {
                        Button(tr("Show as a Top 10 chart")) { setChart(row, true) }
                    }
                    pinButton(row)
                }
            }
        }
    }

    /// One card of a catalog row, as the profile's Landscape posters choose.
    @ViewBuilder
    private func catalogCard(_ meta: MetaSummary, row: CatalogRow, landscape: Bool, suggests: Bool) -> some View {
        Group {
            if landscape {
                LandscapeCard(meta: meta, alwaysLogo: store.layout.alwaysLandscapeLogo, caption: meta.releaseInfo,
                              trailer: cardTrailer(meta, in: row.catalog),
                              onFocus: { show(HeroTitle(meta), cardRow: row.catalog) }, onBlur: { unfocus(HeroTitle(meta)) }) {
                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                }
            } else {
                PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo,
                           onFocus: { show(HeroTitle(meta)) }, onBlur: { unfocus(HeroTitle(meta)) }) {
                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                }
            }
        }
        // Not interested only on the addons' suggestions, not the profile's own lists or library.
        .posterActions(meta, notInterested: suggests) {
            // The hero lets go of a title the row no longer offers.
            if hero?.key == HeroTitle(meta).key { hero = nil }
        }
        // Play/Pause starts the card's Best match, as the Android TV's (#812).
        .onPlayPauseCommand { path.append(Route.play(type: meta.type, id: meta.id, name: meta.name)) }
    }

    /// An addon's catalog row can be a chart (not a media server's library, nor a list).
    private func canChart(_ row: CatalogRow) -> Bool {
        store.kit.canChartRows && rows.contains { $0.catalog == row.catalog }
    }

    private func isChart(_ row: CatalogRow) -> Bool {
        _ = chartsVersion
        return canChart(row) && store.kit.isChartRow(catalog: row.catalog)
    }

    /// Pins an addon's catalog row to the top of Home, or unpins it, as the Android TV's poster menu.
    @ViewBuilder
    private func pinButton(_ row: CatalogRow) -> some View {
        if store.kit.canPinHomeRow(catalog: row.catalog) {
            let pinned: Bool = store.kit.isHomeRowPinned(catalog: row.catalog)
            Button(pinned ? tr("Unpin this row") : tr("Pin this row to the top")) { togglePin(row) }
        }
    }

    private func togglePin(_ row: CatalogRow) {
        Task {
            let key = store.kit.homeRowKeyOf(catalog: row.catalog)
            let saved: [HomeRowChoice]? = try? await store.kit.bridge { completion in
                store.kit.toggleHomeRowPin(key: key, completion: completion)
            }
            if saved != nil { store.homeRowsChanged() } else { pinFailed = true }
        }
    }

    private func setChart(_ row: CatalogRow, _ chart: Bool) {
        store.kit.setChartRow(catalog: row.catalog, chart: chart)
        chartsVersion += 1
    }

    /// The built-in Watchlist row, unless the Trakt or MDBList watchlist it reads is on Home already.
    @ViewBuilder
    private func builtInWatchlistRow(shown: String) -> some View {
        let listed = allRows.contains { ($0.catalog.addonId == "trakt" || $0.catalog.addonId == "mdblist") && $0.catalog.id == "watchlist" }
        let items: [MetaSummary] = listed ? [] : builtInWatchlist.filter { HomeFilter.shared.matches(filter: shown, type: $0.type) }
        if !items.isEmpty {
            PosterRow(title: tr("Watchlist"), items: items) { meta in
                PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo,
                           onFocus: { show(HeroTitle(meta)) }, onBlur: { unfocus(HeroTitle(meta)) }) {
                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                }
                .posterActions(meta)
                .onPlayPauseCommand { path.append(Route.play(type: meta.type, id: meta.id, name: meta.name)) }
            }
        }
    }

    /// New episodes (the Android TV's built-in row): Next Up episodes out this week, each saying
    /// when it aired; Select plays it, as its Continue Watching card does.
    @ViewBuilder
    private func newEpisodesRow(shown: String) -> some View {
        let items: [ProgressSummary] = HomeFilter.shared.matches(filter: shown, type: "series")
            ? newEpisodes.filter { $0.contentId != pendingRemoval?.contentId } : []
        if !items.isEmpty {
            PosterRow(title: tr("New episodes"), items: items) { item in
                PosterCard(name: item.name, poster: item.poster, fallback: item.posterFallback,
                           caption: ["S\(item.season) E\(item.episode)", airedLabel(item)].compactMap { $0 }.joined(separator: " · "),
                           onFocus: { show(HeroTitle(item)) }, onBlur: { unfocus(HeroTitle(item)) }) {
                    openWatching(item)
                }
                .contextMenu {
                    Button(tr("Go to details")) {
                        path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
                    }
                }
            }
        }
    }

    /// The New episodes row's cards, read with Continue Watching.
    private var newEpisodes: [ProgressSummary] {
        _ = store.continueWatching
        return store.kit.recentlyAiredEpisodes()
    }

    /// "Aired today", "Aired yesterday" or "Aired Thursday", as the Android TV's card says it.
    private func airedLabel(_ item: ProgressSummary) -> String? {
        switch Int(store.kit.recentEpisodeAirDay(airDate: item.airDate)) {
        case Int(NewEpisodeAirDay.shared.TODAY): return tr("Aired today")
        case Int(NewEpisodeAirDay.shared.YESTERDAY): return tr("Aired yesterday")
        case Int(NewEpisodeAirDay.shared.WEEKDAY):
            guard let date = item.airDate.flatMap({ Self.airDateFormat.date(from: String($0.prefix(10))) }) else { return nil }
            return tr("Aired %@", Self.weekdayFormat.string(from: date))
        default: return nil
        }
    }

    private static let airDateFormat: DateFormatter = {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = "yyyy-MM-dd"
        return format
    }()

    private static let weekdayFormat: DateFormatter = {
        let format = DateFormatter()
        format.setLocalizedDateFormatFromTemplate("EEEE")
        return format
    }()

    /// The built-in Watchlist fails quietly: what was read last stays.
    private func loadBuiltInWatchlist() async {
        guard store.phase == .ready, !store.isSimple else {
            builtInWatchlist = []
            return
        }
        if let loaded = try? await store.kit.loadHomeWatchlist() {
            builtInWatchlist = loaded
        }
    }

    /// A row's name with its type after it when the profile shows types ("Popular - Movie").
    private func rowTitle(_ row: CatalogRow) -> String {
        guard let type = row.typeLabel else { return row.title }
        return row.title + " - " + tr(type)
    }

    @ViewBuilder
    private var statusMessage: some View {
        if loading && rows.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        } else if let error {
            MessageView(message: error) { Task { await load() } }
        } else if rows.isEmpty && store.phase == .ready {
            MessageView(message: store.addons.isEmpty
                ? "Install an addon in Addons to fill Home."
                : "Your addons have no catalogs to show.")
        }
    }

    /// The addons' rows without the profile's "Not interested" titles and, with Hide watched,
    /// watched ones; a row left empty goes. Reads `hiddenVersion` so a change shows at once.
    private var visibleRows: [CatalogRow] {
        _ = store.hiddenVersion
        return rows.compactMap { row in
            let items = store.kit.visibleCatalogTitles(items: row.items)
            if items.isEmpty { return nil }
            return items.count == row.items.count ? row : row.with(items: items)
        }
    }

    /// The rows the filter keeps.
    private func shownRows(_ shown: String) -> [CatalogRow] {
        allRows.compactMap { HomeFilter.shared.row(filter: shown, row: $0) }
    }

    private var allRows: [CatalogRow] { traktRows + mdbListRows + serverRows + visibleRows }

    /// The filters worth offering for what Home holds (none with only one kind of title).
    private func availableFilters(approved: [MetaSummary]) -> [String] {
        var types: [String] = HomeFilter.shared.rowTypes(rows: allRows)
        types += watching.map(\.contentType)
        types += upcomingShown.map(\.contentType)
        types += approved.map(\.type)
        // A suggested movie on a Home of shows is a second kind of title too.
        types += suggestionRows.flatMap { row in row.items.map(\.meta.type) }
        types += readyTonight.map(\.type)
        return HomeFilter.shared.available(types: types)
    }

    private func label(_ filter: String) -> String {
        switch filter {
        case HomeFilter.shared.MOVIES: return tr("Movies")
        case HomeFilter.shared.SHOWS: return tr("Shows")
        case HomeFilter.shared.ANIME: return tr("Anime")
        default: return tr("All")
        }
    }

    /// Saved quietly: the choice holds on this device even when the website can't be reached.
    private func choose(_ chosen: String) {
        filter = chosen
        Task { _ = try? await store.kit.saveHomeFilter(chosen) }
    }

    /// The Trakt rows fail quietly: Home still has the addons' rows.
    private func loadTrakt() async {
        guard store.phase == .ready, store.traktConnected else {
            traktRows = []
            return
        }
        if let loaded = try? await store.kit.loadTraktRows() {
            traktRows = loaded
        }
    }

    /// The MDBList rows fail quietly too.
    private func loadMdbList() async {
        guard store.phase == .ready, store.mdbListConnected else {
            mdbListRows = []
            return
        }
        if let loaded = try? await store.kit.loadMdbListRows() {
            mdbListRows = loaded
        }
    }

    /// The media server rows fail quietly as well: a server that is off or slow just has none.
    private func loadServers() async {
        guard store.phase == .ready, !store.mediaServers.isEmpty else {
            serverRows = []
            return
        }
        if let loaded = try? await store.kit.loadMediaServerRows() {
            serverRows = loaded
        }
        // What was playing on the servers joins Continue Watching, as on the desktop.
        if (try? await store.kit.mergeServerResume()) == true {
            store.refreshProgress()
        }
    }

    /// Under a filter, only the rows of its kind, as the addons' movie and series rows. A
    /// function of its own, so the body stays quick to type-check.
    @ViewBuilder
    private func suggestionRowsView(shown: String) -> some View {
        let kept: [SuggestionRow] = suggestionRows.filter { HomeFilter.shared.matches(filter: shown, type: $0.items.first?.meta.type) }
        ForEach(kept, id: \.seedId) { row in
            PosterRow(title: tr("Because you watched %@", row.seedName), items: row.items) { item in
                PosterCard(name: item.meta.name, poster: item.meta.poster, caption: reason(item), onFocus: { show(HeroTitle(item.meta)) }, onBlur: { unfocus(HeroTitle(item.meta)) }) {
                    path.append(Route.detail(type: item.meta.type, id: item.meta.id, name: item.meta.name))
                }
                .posterActions(item.meta)
            }
        }
    }

    /// "Because you watched" fails quietly: no rows.
    private func loadSuggestions() async {
        guard store.phase == .ready else { return }
        if let loaded = try? await store.kit.loadBecauseYouWatched() {
            suggestionRows = loaded
        }
    }

    /// Why a title is on a "Because you watched" row, as the Android TV says it.
    private func reason(_ item: SuggestedTitle) -> String {
        suggestionReason(kind: item.reasonKind, name: item.reasonName)
    }

    /// Collections fail quietly: Home still has the rest.
    private func loadCollections() async {
        guard store.phase == .ready else { return }
        guard store.isPaired else {
            collections = []
            return
        }
        if let loaded = try? await store.kit.loadCollections() {
            collections = loaded
        }
    }

    private func load() async {
        guard store.phase == .ready else { return }
        loading = true
        error = nil
        defer { loading = false }
        do {
            rows = try await store.kit.loadHome()
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
