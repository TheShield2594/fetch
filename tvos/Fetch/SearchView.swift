import FetchShared
import SwiftUI

/// Search, as on the Android TV: every addon catalog that takes a search, merged into a top
/// result and one row per type (each title once, best match first), type filters (and "In my
/// library"), a People row from TMDB opening cast pages, completions while typing, and the
/// profile's recent searches on this Apple TV before anything is typed. tvOS's own search field
/// (with dictation) does the typing.
struct SearchView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var query = ""
    @State private var results: SearchResultsSummary?
    @State private var arrangement: SearchArrangement?
    @State private var filter = "all"
    @State private var people: [PersonHitSummary] = []
    @State private var suggestions: [String] = []
    @State private var recent: [String] = []
    @State private var searching = false
    @State private var error: String?
    @State private var confirmingClear = false

    private var trimmed: String { query.trimmingCharacters(in: .whitespaces) }

    /// Without the profile's "Not interested" titles (a search keeps watched ones: someone who
    /// types a title wants to find it).
    private var visibleRows: [CatalogRow] {
        _ = store.hiddenVersion
        return (arrangement?.rows ?? []).compactMap { row in
            let items = store.kit.visibleSuggestions(items: row.items)
            if items.isEmpty { return nil }
            return items.count == row.items.count ? row : row.with(items: items)
        }
    }

    private var visibleTop: MetaSummary? {
        _ = store.hiddenVersion
        guard let top = arrangement?.topResult else { return nil }
        return store.kit.visibleSuggestions(items: [top]).first
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    if trimmed.count < 2 {
                        recentSearches
                    } else {
                        content
                    }
                }
                .padding(.horizontal, 60)
            }
            .searchable(text: $query, prompt: "Movies and shows")
            .searchSuggestions {
                ForEach(suggestions, id: \.self) { title in
                    Text(verbatim: title).searchCompletion(title)
                }
            }
            .onSubmit(of: .search) { remember() }
            .fetchRoutes($path)
        }
        .task(id: store.currentSlot) { recent = store.kit.recentSearches() }
        // Completions once typing pauses briefly, results once it pauses longer; a new query
        // cancels both.
        .task(id: query) {
            let text = trimmed
            guard text.count >= 2 else {
                results = nil
                arrangement = nil
                people = []
                suggestions = []
                error = nil
                return
            }
            try? await Task.sleep(nanoseconds: 150_000_000)
            guard !Task.isCancelled else { return }
            async let completions: Void = loadSuggestions(text)
            try? await Task.sleep(nanoseconds: 350_000_000)
            if !Task.isCancelled { await search(text) }
            await completions
        }
        .onChange(of: filter) { _, _ in arrange() }
        .onChange(of: path.count) { old, new in
            // Opening a result confirms the search, as moving into the results does on the Android TV.
            if new > old { remember() }
        }
        .alert("Clear search history?", isPresented: $confirmingClear) {
            Button("Clear history", role: .destructive) {
                store.kit.clearRecentSearches()
                recent = []
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("All your recent searches will be removed. This can’t be undone.")
        }
    }

    // MARK: - Before typing

    @ViewBuilder
    private var recentSearches: some View {
        if recent.isEmpty {
            VStack(spacing: 12) {
                Text("Start searching").font(.title3)
                Text("Enter at least 2 characters").foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(60)
        } else {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 32) {
                    Text("Recent searches").font(.headline)
                    Button("Clear history") { confirmingClear = true }
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: 24) {
                        ForEach(recent, id: \.self) { search in
                            Button {
                                query = search
                            } label: {
                                Label(search, systemImage: "clock.arrow.circlepath")
                            }
                            .contextMenu {
                                Button("Remove", role: .destructive) { recent = store.kit.forgetSearch(query: search) }
                            }
                            .accessibilityHint(Text(tr("Remove %@ from recent searches", search)))
                        }
                    }
                    .padding(.vertical, 20)
                }
            }
        }
    }

    // MARK: - Results

    @ViewBuilder
    private var content: some View {
        let rows = visibleRows
        if let results, results.catalogsAsked == 0 {
            VStack(spacing: 12) {
                Text("None of your sources can search").font(.title3)
                Text("Add a source that can search, then try again.").foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(60)
        } else if let error, results == nil {
            MessageView(message: error) { Task { await search(trimmed) } }
        } else if let results {
            if !results.isEmpty, let filters = arrangement?.filters, filters.count > 1 {
                filterRow(filters)
            }
            if let top = visibleTop {
                topResult(top)
            }
            if !results.isEmpty && rows.isEmpty && visibleTop == nil && filter != "all" {
                VStack(spacing: 12) {
                    Text("Nothing matches this filter").font(.title3)
                    Text("Try another filter, or All.").foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(40)
            }
            ForEach(rows, id: \.title) { row in
                PosterRow(title: tr(row.title), items: row.items) { meta in
                    PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo) {
                        open(meta)
                    }
                    .contextMenu {
                        // TODO(parity): poster menu
                        Button("Not interested") { store.notInterested(meta) }
                    }
                }
            }
            peopleRow
            if results.isEmpty && people.isEmpty && !searching {
                VStack(spacing: 12) {
                    Text(tr("Nothing found for “%@”.", results.query)).font(.title3)
                    Text("Try searching with different keywords").foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(60)
            }
            if searching {
                ProgressView().frame(maxWidth: .infinity).padding(20)
            }
        } else if searching || !trimmed.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        }
    }

    /// All, Movies, Series (when the results have them) and In my library (when the library has anything).
    private func filterRow(_ filters: [String]) -> some View {
        HStack(spacing: 24) {
            ForEach(filters, id: \.self) { key in
                Button {
                    filter = key
                } label: {
                    if key == filter {
                        Label(tr(filterName(key)), systemImage: "checkmark")
                    } else {
                        Text(tr(filterName(key)))
                    }
                }
            }
        }
        .accessibilityLabel(Text("Filter results"))
    }

    private func filterName(_ key: String) -> String {
        switch key {
        case "movies": "Movies"
        case "series": "Series"
        case "library": "In my library"
        default: "All"
        }
    }

    /// The best match across every type, with the addons that found it.
    private func topResult(_ meta: MetaSummary) -> some View {
        Button {
            open(meta)
        } label: {
            HStack(alignment: .top, spacing: 32) {
                RemoteImage(url: meta.poster, placeholder: meta.name, fallback: meta.posterFallback)
                    .frame(width: 160, height: 240)
                    .clipped()
                VStack(alignment: .leading, spacing: 12) {
                    Text("Top result").font(.caption).foregroundStyle(.secondary)
                    Text(verbatim: meta.name).font(.title2.bold()).lineLimit(2)
                    if let info = meta.releaseInfo, !info.isEmpty {
                        Text(verbatim: info).foregroundStyle(.secondary)
                    }
                    if let sources = sourcesLine(arrangement?.topSources ?? []) {
                        Text(verbatim: sources).font(.caption).foregroundStyle(.secondary)
                    }
                    if let overview = meta.overview, !overview.isEmpty {
                        Text(verbatim: overview).font(.callout).lineLimit(3).frame(maxWidth: 1000, alignment: .leading)
                    }
                }
                .padding(.vertical, 20)
                Spacer(minLength: 0)
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .buttonStyle(.card)
        .contextMenu {
            // TODO(parity): poster menu
            Button("Not interested") { store.notInterested(meta) }
        }
    }

    /// "From Cinemeta, TMDB" or "From Cinemeta, TMDB and 2 more", as the Android TV's top result says.
    private func sourcesLine(_ names: [String]) -> String? {
        guard !names.isEmpty else { return nil }
        if names.count <= 2 { return tr("From %@", names.joined(separator: ", ")) }
        return tr("From %@ and %@ more", names.prefix(2).joined(separator: ", "), String(names.count - 2))
    }

    /// People whose name matches, after the titles; each opens their cast page.
    @ViewBuilder
    private var peopleRow: some View {
        if !people.isEmpty {
            PosterRow(title: tr("People"), items: people) { person in
                Button {
                    path.append(Route.person(id: Int(person.tmdbId), name: person.name))
                } label: {
                    VStack(spacing: 10) {
                        RemoteImage(url: person.photo, placeholder: person.name)
                            .frame(width: 160, height: 160)
                            .clipShape(Circle())
                        Text(verbatim: person.name).font(.caption).lineLimit(1)
                        Text(verbatim: person.knownFor ?? " ")
                            .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    }
                    .frame(width: 200)
                }
                .buttonStyle(.borderless)
            }
        }
    }

    // MARK: - Loading

    private func open(_ meta: MetaSummary) {
        path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
    }

    /// Keeps the search in the profile's recent searches (a longer form replaces an earlier one).
    private func remember() {
        let text = trimmed
        guard text.count >= 2 else { return }
        recent = store.kit.rememberSearch(query: text)
    }

    private func arrange() {
        guard let results else {
            arrangement = nil
            return
        }
        var arranged = store.kit.arrangeSearch(results: results, filter: filter)
        // A filter these results don't offer (no shows this time) goes back to All.
        if filter != "all" && !arranged.filters.contains(filter) {
            filter = "all"
            arranged = store.kit.arrangeSearch(results: results, filter: "all")
        }
        arrangement = arranged
    }

    private func loadSuggestions(_ text: String) async {
        guard let found = try? await store.kit.loadSearchSuggestions(text) else { return }
        guard text == trimmed else { return }
        suggestions = found
    }

    private func search(_ text: String) async {
        searching = true
        error = nil
        defer { searching = false }
        async let foundPeople = try? store.kit.loadSearchPeople(text)
        do {
            let found = try await store.kit.loadSearchResults(text)
            guard text == trimmed else { return }
            results = found
            arrange()
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
        let hits = await foundPeople
        if text == trimmed { people = hits ?? [] }
    }
}
