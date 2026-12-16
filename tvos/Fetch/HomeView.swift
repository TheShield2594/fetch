import FetchShared
import SwiftUI

/// Continue Watching, the profile's Trakt watchlist and lists when it is connected, then a row
/// for each catalog of the installed addons.
struct HomeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var rows: [CatalogRow] = []
    @State private var traktRows: [CatalogRow] = []
    @State private var error: String?
    @State private var loading = false

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    if !store.continueWatching.isEmpty {
                        PosterRow(title: "Continue Watching", items: store.continueWatching) { item in
                            PosterCard(name: item.name, poster: item.poster, caption: item.label, progress: item.upNext ? nil : item.fraction) {
                                path.append(Route.detail(type: item.contentType, id: item.contentId, name: item.name))
                            }
                            .contextMenu {
                                Button("Remove from Continue Watching", role: .destructive) { store.hide(item) }
                            }
                        }
                    }
                    ForEach(traktRows + rows, id: \.catalog) { row in
                        PosterRow(title: row.title, items: row.items) { meta in
                            PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                            }
                        }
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
        .onAppear {
            store.refreshProgress()
            // A title added on its page shows here on the way back (the kit keeps what it read).
            Task { await loadTrakt() }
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
