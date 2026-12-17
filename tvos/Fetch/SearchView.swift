import FetchShared
import SwiftUI

/// Search across every addon catalog that takes a search, one row per catalog.
struct SearchView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var query = ""
    @State private var rows: [CatalogRow] = []
    @State private var searching = false
    @State private var error: String?

    /// Without the profile's "Not interested" titles (a search keeps watched ones: someone who
    /// types a title wants to find it).
    private var visibleRows: [CatalogRow] {
        _ = store.hiddenVersion
        return rows.compactMap { row in
            let items = store.kit.visibleSuggestions(items: row.items)
            if items.isEmpty { return nil }
            return items.count == row.items.count ? row : CatalogRow(catalog: row.catalog, title: row.title, items: items)
        }
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    ForEach(visibleRows, id: \.catalog) { row in
                        PosterRow(title: row.title, items: row.items) { meta in
                            PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                            }
                            .contextMenu {
                                Button("Not interested") { store.notInterested(meta) }
                            }
                        }
                    }
                    if searching && rows.isEmpty {
                        ProgressView().frame(maxWidth: .infinity).padding(60)
                    } else if let error {
                        MessageView(message: error)
                    } else if rows.isEmpty && query.count >= 2 && !searching {
                        MessageView(message: tr("Nothing found for “%@”.", query))
                    }
                }
                .padding(.horizontal, 60)
            }
            .searchable(text: $query, prompt: "Movies and shows")
            .fetchRoutes($path)
        }
        // Waits for typing to pause, and a new query cancels the last search.
        .task(id: query) {
            let text = query.trimmingCharacters(in: .whitespaces)
            guard text.count >= 2 else {
                rows = []
                return
            }
            try? await Task.sleep(nanoseconds: 500_000_000)
            guard !Task.isCancelled else { return }
            await search(text)
        }
    }

    private func search(_ text: String) async {
        searching = true
        error = nil
        defer { searching = false }
        do {
            rows = try await store.kit.searchCatalogs(text)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
