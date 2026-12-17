import FetchShared
import SwiftUI

/// Discover, as on the Android TV: every catalog of a type in one grid. Movies and series browse
/// TMDB when the profile has TMDB on (Genre, Year, Rating and Sort cover the whole catalog);
/// other types, or no TMDB, merge the addons' catalogs (Genre only). Hide watched starts on, and
/// a Trending row sits over the grid while nothing narrows it.
struct DiscoverView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var types: [String] = []
    @State private var type: String?
    @State private var setup: DiscoverSetup?
    @State private var genre: String?
    @State private var year: DiscoverYear?
    @State private var minRating = 0
    @State private var sort = 0
    @State private var hideWatched = true
    @State private var titles: [MetaSummary] = []
    @State private var trending: [MetaSummary] = []
    @State private var cursor: DiscoverCursor?
    @State private var reachedEnd = false
    @State private var loading = false
    @State private var error: String?
    /// Bumped by every change of type or filter, so a page still loading for the old one is dropped.
    @State private var generation = 0

    private let columns = Array(repeating: GridItem(.fixed(220), spacing: 48), count: 6)

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    if types.count > 1 {
                        Picker("Type", selection: Binding(get: { type ?? "" }, set: { chooseType($0) })) {
                            ForEach(types, id: \.self) { Text(typeLabel($0)).tag($0) }
                        }
                        .pickerStyle(.segmented)
                    }
                    if setup != nil { filterBar }
                    if showsShelf && !trending.isEmpty {
                        PosterRow(title: tr("Trending now"), items: trending) { meta in
                            PosterCard(name: meta.name, poster: meta.poster, caption: meta.releaseInfo) {
                                path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                            }
                        }
                    }
                    if !titles.isEmpty {
                        Text(gridHeading).font(.title3).foregroundStyle(.secondary)
                    }
                    LazyVGrid(columns: columns, spacing: 56) {
                        ForEach(Array(titles.enumerated()), id: \.element.id) { index, title in
                            NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                                PosterLabel(name: title.name, poster: title.poster)
                            }
                            .buttonStyle(.card)
                            .onAppear {
                                if index >= titles.count - 6 { Task { await loadMore() } }
                            }
                        }
                    }
                    if loading {
                        ProgressView().frame(maxWidth: .infinity).padding()
                    } else if let error {
                        MessageView(message: error) { Task { await loadMore() } }
                    } else if types.isEmpty && store.phase == .ready {
                        MessageView(message: tr("Add a source with catalogs to browse them here"))
                    } else if reachedEnd && titles.isEmpty {
                        emptyState
                    }
                }
                .padding(.horizontal, 64)
            }
            .fetchRoutes($path)
        }
        .task(id: "\(store.addonsVersion)-\(store.currentSlot)-\(store.isPaired)-\(store.resumeCount)") { await start() }
    }

    /// Year, rating and sort only reach TMDB; addon catalogs take a genre.
    private var filterBar: some View {
        HStack(spacing: 24) {
            if let setup, !setup.genres.isEmpty {
                menu(genre ?? tr("All genres")) {
                    option(tr("All genres"), selected: genre == nil) { genre = nil }
                    ForEach(setup.genres, id: \.self) { name in
                        option(name, selected: genre == name) { genre = name }
                    }
                }
            }
            if let setup, setup.viaTmdb {
                menu(yearLabel(year)) {
                    option(tr("Any year"), selected: year == nil) { year = nil }
                    ForEach(setup.years, id: \.self) { choice in
                        option(yearLabel(choice), selected: year == choice) { year = choice }
                    }
                }
                menu(ratingLabel(minRating)) {
                    option(tr("Any rating"), selected: minRating == 0) { minRating = 0 }
                    ForEach(setup.ratings.map(\.intValue), id: \.self) { rating in
                        option(ratingLabel(rating), selected: minRating == rating) { minRating = rating }
                    }
                }
                menu(sortLabel(sort)) {
                    ForEach(0..<4, id: \.self) { index in
                        option(sortLabel(index), selected: sort == index) { sort = index }
                    }
                }
            }
            Toggle(tr("Hide watched"), isOn: Binding(get: { hideWatched }, set: { hideWatched = $0; restart() }))
                .fixedSize()
            if filtersSet {
                Button(tr("Reset")) {
                    genre = nil
                    year = nil
                    minRating = 0
                    sort = 0
                    hideWatched = true
                    restart()
                }
            }
        }
    }

    private func menu<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        Menu(content: content) { Text(verbatim: title) }
    }

    /// A menu choice, checked when [selected]; choosing it reloads the grid.
    private func option(_ title: String, selected: Bool, choose: @escaping () -> Void) -> some View {
        Button {
            guard !selected else { return }
            choose()
            restart()
        } label: {
            if selected { Label(title, systemImage: "checkmark") } else { Text(verbatim: title) }
        }
    }

    private var filtersSet: Bool { genre != nil || year != nil || minRating != 0 || sort != 0 || !hideWatched }

    /// The Trending row shows only over the whole, unsorted catalog.
    private var showsShelf: Bool { genre == nil && year == nil && minRating == 0 && sort == 0 }

    @ViewBuilder
    private var emptyState: some View {
        if filtersSet {
            VStack(alignment: .leading, spacing: 16) {
                Text("Nothing matches these filters").font(.headline)
                Text(year != nil || minRating != 0
                    ? tr("Try a wider year range or a lower rating")
                    : tr("Try another genre, or clear the filters to include what you've watched"))
                    .foregroundStyle(.secondary)
                Button(tr("Clear filters")) {
                    genre = nil
                    year = nil
                    minRating = 0
                    sort = 0
                    hideWatched = false
                    restart()
                }
            }
        } else {
            VStack(alignment: .leading, spacing: 16) {
                Text("No content found").font(.headline)
                Text("Try a different genre or catalog").foregroundStyle(.secondary)
            }
        }
    }

    private var gridHeading: String {
        switch type {
        case "movie": tr("All movies")
        case "series": tr("All series")
        default: tr("All titles")
        }
    }

    private func typeLabel(_ type: String) -> String {
        switch type {
        case "movie": tr("Movies")
        case "series": tr("Shows")
        default: type.prefix(1).uppercased() + type.dropFirst()
        }
    }

    private func yearLabel(_ year: DiscoverYear?) -> String { FilterLabels.year(year) }

    private func ratingLabel(_ rating: Int) -> String { FilterLabels.rating(rating) }

    private func sortLabel(_ index: Int) -> String { FilterLabels.sort(index) }

    // MARK: - Loading

    /// On open, and when the addons, profile or pairing change: the types again, then the grid.
    private func start() async {
        guard store.phase == .ready else { return }
        types = store.kit.discoverTypes()
        // Opens on the type last browsed on this profile, as the Android TV does.
        if let last = store.kit.discoverLastType(), types.contains(last) {
            type = last
        } else if type == nil || !types.contains(type ?? "") {
            type = types.first
        }
        await loadSetup()
    }

    private func chooseType(_ choice: String) {
        guard choice != type else { return }
        type = choice
        Task { await loadSetup() }
    }

    private func loadSetup() async {
        guard let type else {
            setup = nil
            titles = []
            return
        }
        setup = try? await store.kit.loadDiscoverSetup(type: type)
        // The type's filters as last chosen on this profile, else the defaults (Hide watched on).
        let saved = store.kit.savedDiscoverQuery(type: type)
        genre = saved?.genre
        year = saved?.year.flatMap { year in setup?.years.contains(year) == true ? year : nil }
        minRating = Int(saved?.minRating ?? 0)
        sort = Int(saved?.sort ?? 0)
        hideWatched = saved?.hideWatched ?? true
        if minRating != 0, !(setup?.ratings.map(\.intValue).contains(minRating) ?? false) { minRating = 0 }
        // A genre or filter the new setup doesn't offer is dropped.
        if let genre, !(setup?.genres.contains(genre) ?? false) { self.genre = nil }
        if setup?.viaTmdb != true {
            year = nil
            minRating = 0
            sort = 0
        }
        restart()
    }

    /// Starts the grid over for the current type and filters, and the Trending row with it.
    private func restart() {
        if let type {
            store.kit.rememberDiscover(query: DiscoverQuery(
                type: type, genre: genre, year: year, minRating: Int32(minRating), sort: Int32(sort), hideWatched: hideWatched
            ))
        }
        generation += 1
        titles = []
        cursor = nil
        reachedEnd = false
        error = nil
        loading = false
        Task { await loadMore() }
        Task { await loadTrending() }
    }

    private func loadTrending() async {
        let started = generation
        guard let type, showsShelf else {
            trending = []
            return
        }
        let found = (try? await store.kit.loadDiscoverTrending(type: type, hideWatched: hideWatched)) ?? []
        guard started == generation else { return }
        trending = found
    }

    private func loadMore() async {
        guard let type, !loading, !reachedEnd else { return }
        let started = generation
        loading = true
        error = nil
        defer { if started == generation { loading = false } }
        let query = DiscoverQuery(
            type: type,
            genre: genre,
            year: year,
            minRating: Int32(minRating),
            sort: Int32(sort),
            hideWatched: hideWatched
        )
        do {
            let page = try await store.kit.loadDiscover(query, after: cursor)
            guard started == generation else { return }
            let known = Set(titles.map(\.id))
            titles.append(contentsOf: page.titles.filter { !known.contains($0.id) })
            cursor = page.next
            if page.next == nil { reachedEnd = true }
        } catch is CancellationError {
            return
        } catch {
            guard started == generation else { return }
            self.error = error.localizedDescription
        }
    }
}
