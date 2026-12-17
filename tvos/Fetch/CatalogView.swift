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
    /// The last load stopped after its few pages of only hidden titles, before the catalog's end:
    /// no poster is left to load more as it shows, so a button does.
    @State private var stalled = false
    @State private var genres: CatalogGenres?
    /// The genre shown; nil for the catalog as Home shows it.
    @State private var genre: String?
    /// Bumped when the genre changes, so a page still loading for the old one is dropped.
    @State private var generation = 0

    private static let hiddenPagesPerLoad = 5
    private let columns = Array(repeating: GridItem(.fixed(220), spacing: 48), count: 6)

    var body: some View {
        ScrollView {
            if let genres, !genres.options.isEmpty {
                genreMenu(genres)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 64)
                    .padding(.bottom, 24)
            }
            let shown = visible(titles)
            if !loading && reachedEnd && shown.isEmpty && error == nil {
                Text("No titles found").foregroundStyle(.secondary).padding()
            }
            LazyVGrid(columns: columns, spacing: 56) {
                ForEach(Array(shown.enumerated()), id: \.offset) { index, title in
                    NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                        PosterLabel(name: title.name, poster: title.poster)
                    }
                    .buttonStyle(.card)
                    .contextMenu {
                        if !isServerLibrary {
                            Button("Not interested") { store.notInterested(title) }
                        }
                    }
                    .onAppear {
                        if index >= shown.count - 6 { Task { await loadMore() } }
                    }
                }
            }
            .padding(.horizontal, 64)
            if loading {
                ProgressView().padding()
            }
            if let error {
                MessageView(message: error) { Task { await loadMore() } }
            } else if stalled && !loading && !reachedEnd {
                Button("Load more") { Task { await loadMore() } }
                    .padding()
            }
        }
        .navigationTitle(catalog.name)
        .task {
            if genres == nil {
                let found = store.kit.catalogGenres(catalog: catalog)
                genres = found
                if found.required { genre = found.homeGenre }
            }
            await loadMore()
        }
    }

    /// A media server's library is the profile's own: it keeps every title.
    private var isServerLibrary: Bool { catalog.addonId == "mediaserver" }

    /// [items] without the profile's "Not interested" titles and, with Hide watched, watched
    /// ones, as the Android TV's See all. Reads `hiddenVersion` so a change shows at once.
    private func visible(_ items: [MetaSummary]) -> [MetaSummary] {
        _ = store.hiddenVersion
        return isServerLibrary ? items : store.kit.visibleCatalogTitles(items: items)
    }

    /// Genre: All genres (unless the addon needs one) and each the catalog declares, as the
    /// Android TV's See all.
    private func genreMenu(_ genres: CatalogGenres) -> some View {
        Menu {
            if !genres.required {
                Button { choose(nil) } label: {
                    if genre == nil { Label("All genres", systemImage: "checkmark") } else { Text("All genres") }
                }
            }
            ForEach(genres.options, id: \.self) { option in
                Button { choose(option) } label: {
                    if option == genre { Label(option, systemImage: "checkmark") } else { Text(verbatim: option) }
                }
            }
        } label: {
            Label(genre ?? tr("All genres"), systemImage: "line.3.horizontal.decrease.circle")
        }
    }

    private func choose(_ option: String?) {
        guard option != genre else { return }
        genre = option
        generation += 1
        titles = []
        fetched = 0
        reachedEnd = false
        stalled = false
        error = nil
        loading = false
        Task { await loadMore() }
    }

    private func loadMore() async {
        guard !loading, !reachedEnd else { return }
        let started = generation
        loading = true
        error = nil
        stalled = false
        defer { if started == generation { loading = false } }
        do {
            // A page the profile's limits hid entirely isn't the end: go on to the next one,
            // a few at most per scroll.
            for _ in 0..<Self.hiddenPagesPerLoad {
                let page = try await store.kit.loadCatalog(catalog, skip: fetched, genre: genre)
                // Another genre was chosen meanwhile: this page is the old one's.
                guard started == generation else { return }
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
                // A page of only hidden titles goes on to the next, as one the limits hid.
                if !visible(fresh).isEmpty { return }
            }
            stalled = true
        } catch is CancellationError {
            return
        } catch {
            guard started == generation else { return }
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
