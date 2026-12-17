import FetchShared
import SwiftUI

/// Continue Watching, the profile's Trakt and MDBList watchlists and lists when they are
/// connected, "Recently added" from its media servers, then a row for each catalog of the
/// installed addons. Above them, with more than one kind of title on Home, the Android TV's
/// filter: All · Movies · Shows (· Anime).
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

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    let approved = store.kit.approvedTitles()
                    let filters = availableFilters(approved: approved)
                    let shown = filters.contains(filter) ? filter : HomeFilter.shared.ALL
                    if !filters.isEmpty {
                        Picker("Show on Home", selection: Binding(get: { shown }, set: choose)) {
                            ForEach(filters, id: \.self) { name in
                                Text(label(name)).tag(name)
                            }
                        }
                        .pickerStyle(.segmented)
                        .frame(maxWidth: 900)
                    }
                    let continueWatching = store.continueWatching.filter { HomeFilter.shared.matches(filter: shown, type: $0.contentType) }
                    if !continueWatching.isEmpty {
                        PosterRow(title: tr("Continue Watching"), items: continueWatching) { item in
                            PosterCard(name: item.name, poster: item.poster, caption: item.label, progress: item.upNext ? nil : item.fraction) {
                                path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
                            }
                            .contextMenu {
                                Button("Remove from Continue Watching", role: .destructive) { store.hide(item) }
                            }
                        }
                    }
                    // A kids profile's approved titles, from the website, as on the Android TV.
                    ForEach([("movie", tr("Movies for you")), ("series", tr("Shows for you"))], id: \.0) { row in
                        let items = approved.filter { ($0.type == "movie") == (row.0 == "movie") }
                        if !items.isEmpty && HomeFilter.shared.matches(filter: shown, type: row.0) {
                            PosterRow(title: row.1, items: items) { meta in
                                PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                                }
                            }
                        }
                    }
                    // "Because you watched": TMDB's picks for the last titles finished, each with why.
                    suggestionRowsView(shown: shown)
                    // The profile's collections from the website: pinned ones above the catalogs.
                    // Like the Android TV's, they show under All only.
                    let shownCollections = shown == HomeFilter.shared.ALL ? collections : []
                    ForEach(shownCollections.filter(\.pinned), id: \.id) { collection in
                        CollectionRow(collection: collection)
                    }
                    ForEach(allRows.compactMap { HomeFilter.shared.row(filter: shown, row: $0) }, id: \.catalog) { row in
                        PosterRow(title: row.title, items: row.items) { meta in
                            PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                            }
                        }
                        // An addon catalog's or media server library's row: all of it, a page at
                        // a time (Trakt's and MDBList's rows already hold their whole list).
                        if row.catalog.addonId != "trakt" && row.catalog.addonId != "mdblist" {
                            NavigationLink(value: Route.catalog(row.catalog)) {
                                Text("View all")
                            }
                        }
                    }
                    ForEach(shownCollections.filter { !$0.pinned }, id: \.id) { collection in
                        CollectionRow(collection: collection)
                    }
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
                .padding(.horizontal, 60)
            }
            .fetchRoutes()
        }
        .task(id: store.addonsVersion) { await load() }
        .task(id: store.traktConnected) { await loadTrakt() }
        .task(id: store.mdbListConnected) { await loadMdbList() }
        .task(id: store.mediaServersVersion) { await loadServers() }
        // The website doesn't version collections for the sync, so they're read again on resume too.
        .task(id: "\(store.addonsVersion)-\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)") { await loadCollections() }
        // Again when a title is finished (Continue Watching changes with it) and on resume, for the
        // website's TMDB settings.
        .task(id: "\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)-\(store.continueWatching.map(\.contentId).joined(separator: ","))") {
            await loadSuggestions()
        }
        // The profile's filter, read again as another device may have changed it on the website.
        .task(id: "\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)") { filter = store.kit.homeFilter() }
        .onChange(of: store.isPaired) { _, paired in
            // A folder open from the website's collections closes with the sign-out.
            if !paired { path = NavigationPath() }
        }
        .onAppear {
            store.refreshProgress()
            // A title added on its page shows here on the way back (the kit keeps what it read).
            Task { await loadTrakt() }
            Task { await loadMdbList() }
        }
    }

    private var allRows: [CatalogRow] { traktRows + mdbListRows + serverRows + rows }

    /// The filters worth offering for what Home holds (none with only one kind of title).
    private func availableFilters(approved: [MetaSummary]) -> [String] {
        var types: [String] = HomeFilter.shared.rowTypes(rows: allRows)
        types += store.continueWatching.map(\.contentType)
        types += approved.map(\.type)
        // A suggested movie on a Home of shows is a second kind of title too.
        types += suggestionRows.flatMap { row in row.items.map(\.meta.type) }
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
                PosterCard(name: item.meta.name, poster: item.meta.poster, caption: reason(item)) {
                    path.append(Route.detail(type: item.meta.type, id: item.meta.id, name: item.meta.name))
                }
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
        switch item.reasonKind {
        case SuggestionReasons.shared.COLLECTION: return tr("Also in %@", item.reasonName)
        case SuggestionReasons.shared.DIRECTOR: return tr("Also directed by %@", item.reasonName)
        case SuggestionReasons.shared.CREATOR: return tr("Also created by %@", item.reasonName)
        case SuggestionReasons.shared.WRITER: return tr("Also written by %@", item.reasonName)
        default: return tr("Also stars %@", item.reasonName)
        }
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
