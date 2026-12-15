import FetchShared
import SwiftUI

/// One catalog's titles as a poster grid, loading the next page near the end.
struct CatalogView: View {
    let catalog: CatalogSummary

    @EnvironmentObject private var store: AddonStore
    @State private var titles: [MetaSummary] = []
    @State private var error: String?
    @State private var loading = false
    @State private var reachedEnd = false

    private let columns = Array(repeating: GridItem(.fixed(220), spacing: 48), count: 6)

    var body: some View {
        ScrollView {
            LazyVGrid(columns: columns, spacing: 56) {
                ForEach(Array(titles.enumerated()), id: \.offset) { index, title in
                    NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                        PosterLabel(name: title.name, poster: title.poster)
                    }
                    .buttonStyle(.card)
                    .onAppear {
                        if index >= titles.count - 6 { Task { await loadMore() } }
                    }
                }
            }
            .padding(.horizontal, 64)
            if loading {
                ProgressView().padding()
            }
            if let error {
                MessageView(message: error) { Task { await loadMore() } }
            }
        }
        .navigationTitle(catalog.name)
        .task { await loadMore() }
    }

    private func loadMore() async {
        guard !loading, !reachedEnd else { return }
        loading = true
        error = nil
        defer { loading = false }
        do {
            let page = try await store.kit.loadCatalog(catalog, skip: titles.count)
            // A page that adds nothing new is the end (some addons repeat their last page).
            let known = Set(titles.map(\.id))
            let fresh = page.filter { !known.contains($0.id) }
            if fresh.isEmpty { reachedEnd = true }
            titles.append(contentsOf: fresh)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// A poster with its title over the bottom edge, for grids where the card is the link.
private struct PosterLabel: View {
    let name: String
    let poster: String?

    var body: some View {
        RemoteImage(url: poster, placeholder: name)
            .frame(width: 220, height: 330)
            .clipped()
            .accessibilityLabel(name)
    }
}
