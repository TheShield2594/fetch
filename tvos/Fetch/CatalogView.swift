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
    /// See all's filters on the titles loaded, as the Android TV's: year, lowest rating, sort
    /// (0 catalog order, 1 highest rated, 2 newest, 3 title) and Hide watched.
    @State private var year: DiscoverYear?
    @State private var minRating = 0
    @State private var sort = 0
    @State private var hideWatched = false

    private static let hiddenPagesPerLoad = 5
    @Environment(\.cardMetrics) private var metrics

    var body: some View {
        ScrollView {
            filterBar
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 64)
                .padding(.bottom, 24)
            let shown = visible(titles)
            if !loading && reachedEnd && shown.isEmpty && error == nil {
                if filtering {
                    VStack(alignment: .leading, spacing: 16) {
                        Text("Nothing matches these filters").font(.headline)
                        Button(tr("Clear filters")) { clearFilters() }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 64)
                } else {
                    Text("No titles found").foregroundStyle(.secondary).padding()
                }
            }
            LazyVGrid(columns: metrics.gridColumns, spacing: 56) {
                ForEach(Array(shown.enumerated()), id: \.offset) { index, title in
                    NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                        PosterLabel(name: title.name, poster: title.poster, fallback: title.posterFallback)
                    }
                    .posterButton()
                    // A media server's library is the profile's own: no Not interested there.
                    .posterActions(title, notInterested: !isServerLibrary)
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
    /// ones, as the Android TV's See all, then through the year, rating, sort and Hide watched
    /// chosen here. Reads `hiddenVersion` and `resumeCount` so a change shows at once.
    private func visible(_ items: [MetaSummary]) -> [MetaSummary] {
        _ = store.hiddenVersion
        _ = store.resumeCount
        let allowed = isServerLibrary ? items : store.kit.visibleCatalogTitles(items: items)
        guard filtering else { return allowed }
        return store.kit.seeAllFilter(items: allowed, year: year, minRating: Int32(minRating), sort: Int32(sort), hideWatched: hideWatched)
    }

    private var filtering: Bool { year != nil || minRating != 0 || sort != 0 || hideWatched }

    /// Genre (when the catalog has genres), Year, Rating, Sort and Hide watched, as the Android
    /// TV's See all filter bar. Only the genre loads the catalog again; the rest work on what is
    /// loaded.
    private var filterBar: some View {
        HStack(spacing: 24) {
            if let genres, !genres.options.isEmpty {
                genreMenu(genres)
            }
            Menu {
                option(tr("Any year"), selected: year == nil) { year = nil }
                ForEach(store.kit.seeAllYears(), id: \.self) { choice in
                    option(FilterLabels.year(choice), selected: year == choice) { year = choice }
                }
            } label: { Text(verbatim: FilterLabels.year(year)) }
            Menu {
                option(tr("Any rating"), selected: minRating == 0) { minRating = 0 }
                ForEach(store.kit.seeAllRatings().map(\.intValue), id: \.self) { rating in
                    option(FilterLabels.rating(rating), selected: minRating == rating) { minRating = rating }
                }
            } label: { Text(verbatim: FilterLabels.rating(minRating)) }
            Menu {
                ForEach(0..<4, id: \.self) { index in
                    option(FilterLabels.sort(index), selected: sort == index) { sort = index }
                }
            } label: { Text(verbatim: FilterLabels.sort(sort)) }
            Toggle(tr("Hide watched"), isOn: $hideWatched)
                .fixedSize()
            if filtering || (genre != nil && genres?.required != true) {
                Button(tr("Clear filters")) { clearFilters() }
            }
        }
    }

    /// A menu choice, checked when [selected].
    private func option(_ title: String, selected: Bool, choose: @escaping () -> Void) -> some View {
        Button {
            guard !selected else { return }
            choose()
        } label: {
            if selected { Label(title, systemImage: "checkmark") } else { Text(verbatim: title) }
        }
    }

    private func clearFilters() {
        year = nil
        minRating = 0
        sort = 0
        hideWatched = false
        if genres?.required != true { choose(nil) }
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
                // So does one the filters here leave empty.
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
    /// The addon's poster, when [poster] is the profile's custom one and doesn't load.
    var fallback: String? = nil
    /// Something is drawn over the picture, which then takes its corners and focus effect with it ([cardPicture]).
    var overlaid = false
    @Environment(\.cardMetrics) private var metrics

    var body: some View {
        if overlaid { picture } else { picture.cardPicture() }
    }

    private var picture: some View {
        RemoteImage(url: poster, placeholder: name, fallback: fallback)
            .frame(width: metrics.posterWidth, height: metrics.posterWidth * 1.5)
            .clipped()
            .accessibilityLabel(name)
    }
}

/// The Year, Rating and Sort filters' wording, for Discover and See all.
enum FilterLabels {
    static func year(_ year: DiscoverYear?) -> String {
        guard let year else { return tr("Any year") }
        if year.from > 0 && year.from == year.to { return String(year.from) }
        if year.from == 0 { return tr("Before %@", String(year.to + 1)) }
        return tr("%@s", String(year.from))
    }

    static func rating(_ rating: Int) -> String {
        rating == 0 ? tr("Any rating") : tr("%@+", String(rating))
    }

    static func sort(_ index: Int) -> String {
        switch index {
        case 1: tr("Highest rated")
        case 2: tr("Newest")
        case 3: tr("Title A–Z")
        default: tr("Catalog order")
        }
    }
}
