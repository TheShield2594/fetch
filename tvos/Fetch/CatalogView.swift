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

    private let columns = Array(repeating: GridItem(.fixed(240), spacing: 48), count: 6)

    var body: some View {
        ScrollView {
            LazyVGrid(columns: columns, spacing: 64) {
                ForEach(Array(titles.enumerated()), id: \.offset) { index, title in
                    PosterCard(title: title)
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
                VStack(spacing: 16) {
                    Text(error).foregroundStyle(.secondary)
                    Button("Try again") { Task { await loadMore() } }
                }
                .padding()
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

/// A focusable poster with its title, in tvOS's card style.
private struct PosterCard: View {
    let title: MetaSummary

    var body: some View {
        VStack(spacing: 12) {
            poster
            Text(title.name)
                .font(.caption)
                .lineLimit(1)
                .frame(width: 240)
            if let year = title.releaseInfo {
                Text(year).font(.caption2).foregroundStyle(.secondary)
            }
        }
    }

    private var poster: some View {
        Button {} label: {
            AsyncImage(url: title.poster.flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(contentMode: .fill)
            } placeholder: {
                ZStack {
                    Color.white.opacity(0.08)
                    Text(title.name)
                        .font(.caption)
                        .multilineTextAlignment(.center)
                        .padding(8)
                }
            }
            .frame(width: 240, height: 360)
            .clipped()
        }
        .buttonStyle(.card)
        .accessibilityLabel(title.name)
    }
}
