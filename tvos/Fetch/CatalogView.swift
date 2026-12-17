import FetchShared
import SwiftUI

/// One catalog's titles as a poster grid, loading the next page near the end.
struct CatalogView: View {
    let catalog: CatalogSummary

    @EnvironmentObject private var store: AddonStore
    @State private var titles: [MetaSummary] = []
    /// How many titles the catalog has sent, counting ones the profile's limits hid.
    @State private var fetched = 0
    @State private var error: String?
    @State private var loading = false
    @State private var reachedEnd = false

    private static let hiddenPagesPerLoad = 5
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
            // A page the profile's limits hid entirely isn't the end: go on to the next one,
            // a few at most per scroll.
            for _ in 0..<Self.hiddenPagesPerLoad {
                let page = try await store.kit.loadCatalog(catalog, skip: fetched)
                if page.fetched == 0 {
                    reachedEnd = true
                    return
                }
                fetched += Int(page.fetched)
                // A page that shows titles but none new is the end (some addons repeat their
                // last page).
                let known = Set(titles.map(\.id))
                let fresh = page.titles.filter { !known.contains($0.id) }
                if fresh.isEmpty && !page.titles.isEmpty {
                    reachedEnd = true
                    return
                }
                titles.append(contentsOf: fresh)
                if !fresh.isEmpty { return }
            }
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// A poster with its title over the bottom edge, for grids where the card is the link.
struct PosterLabel: View {
    let name: String
    let poster: String?

    var body: some View {
        RemoteImage(url: poster, placeholder: name)
            .frame(width: 220, height: 330)
            .clipped()
            .accessibilityLabel(name)
    }
}
