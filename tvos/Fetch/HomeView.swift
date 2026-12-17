import FetchShared
import SwiftUI

/// Continue Watching, the profile's Trakt and MDBList watchlists and lists when they are
/// connected, "Recently added" from its media servers, then a row for each catalog of the
/// installed addons.
struct HomeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var rows: [CatalogRow] = []
    @State private var traktRows: [CatalogRow] = []
    @State private var mdbListRows: [CatalogRow] = []
    @State private var serverRows: [CatalogRow] = []
    @State private var collections: [CollectionSummary] = []
    @State private var error: String?
    @State private var loading = false

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    if !store.continueWatching.isEmpty {
                        PosterRow(title: tr("Continue Watching"), items: store.continueWatching) { item in
                            PosterCard(name: item.name, poster: item.poster, caption: item.label, progress: item.upNext ? nil : item.fraction) {
                                path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
                            }
                            .contextMenu {
                                Button("Remove from Continue Watching", role: .destructive) { store.hide(item) }
                            }
                        }
                    }
                    // A kids profile's approved titles, from the website, as on the Android TV.
                    let approved = store.kit.approvedTitles()
                    ForEach([("movie", tr("Movies for you")), ("series", tr("Shows for you"))], id: \.0) { row in
                        let items = approved.filter { ($0.type == "movie") == (row.0 == "movie") }
                        if !items.isEmpty {
                            PosterRow(title: row.1, items: items) { meta in
                                PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                    path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                                }
                            }
                        }
                    }
                    // The profile's collections from the website: pinned ones above the catalogs.
                    ForEach(collections.filter(\.pinned), id: \.id) { collection in
                        CollectionRow(collection: collection)
                    }
                    ForEach(traktRows + mdbListRows + serverRows + visibleRows, id: \.catalog) { row in
                        let suggests = rows.contains { $0.catalog == row.catalog }
                        PosterRow(title: row.title, items: row.items) { meta in
                            PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                            }
                            .contextMenu {
                                // The addons' suggestions, not the profile's own lists or library.
                                if suggests {
                                    Button("Not interested") { store.notInterested(meta) }
                                }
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
                    ForEach(collections.filter { !$0.pinned }, id: \.id) { collection in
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

    /// The addons' rows without the profile's "Not interested" titles and, with Hide watched,
    /// watched ones; a row left empty goes. Reads `hiddenVersion` so a change shows at once.
    private var visibleRows: [CatalogRow] {
        _ = store.hiddenVersion
        return rows.compactMap { row in
            let items = store.kit.visibleCatalogTitles(items: row.items)
            if items.isEmpty { return nil }
            return items.count == row.items.count ? row : CatalogRow(catalog: row.catalog, title: row.title, items: items)
        }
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
