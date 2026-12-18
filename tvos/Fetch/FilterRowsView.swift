import FetchShared
import SwiftUI

/// Settings › Edit filter rows, as the Android TV's: Home rows built from filters over a media
/// server's library or an addon catalog that takes a genre. A library row shows after its
/// "Recently added" row, an addon's after its catalog's. Kept for this profile on this Apple TV.
struct FilterRowsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var rows: [FilterRowSummary] = []
    @State private var hasSources = true
    @State private var saveFailed = false

    var body: some View {
        List {
            Section {
                NavigationLink("New filter row") { FilterRowEditor(row: nil, onDone: reload) }
                    .disabled(!hasSources)
                if !hasSources {
                    Text("Connect a media server or install an addon with genre catalogs to build a filter row.")
                        .foregroundStyle(.secondary)
                } else if rows.isEmpty {
                    Text("No filter rows yet.").foregroundStyle(.secondary)
                }
            }
            if !rows.isEmpty {
                Section {
                    ForEach(rows, id: \.id) { row in
                        NavigationLink {
                            FilterRowEditor(row: row, onDone: reload)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(verbatim: row.title)
                                Text(row.sourceLabel ?? tr("This row’s source is no longer available."))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .contextMenu {
                            Button("Delete", role: .destructive) { delete(row) }
                        }
                    }
                }
            }
        }
        .navigationTitle("Filter rows")
        .onAppear(perform: reload)
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    private func reload() {
        rows = store.kit.filterRows()
        hasSources = !store.kit.filterRowSources().isEmpty
    }

    private func delete(_ row: FilterRowSummary) {
        if store.kit.removeFilterRow(id: row.id) {
            store.filterRowsChanged()
            reload()
        } else {
            saveFailed = true
        }
    }
}

/// A new filter row, or one to change: its name, source and filters. An addon catalog takes only
/// a genre; a library also takes years, watched, a lowest rating and an order.
private struct FilterRowEditor: View {
    let row: FilterRowSummary?
    let onDone: () -> Void
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    /// One id for each visit to the editor, so saving twice can't add two rows.
    @State private var id = UUID().uuidString
    @State private var title = ""
    @State private var sourceKey = ""
    @State private var genre: String?
    @State private var yearFrom = 0
    @State private var yearTo = 0
    @State private var watched = "Any"
    @State private var minRating = 0.0
    @State private var sort = "Date added"
    @State private var descending = true
    @State private var sources: [FilterRowSourceOption] = []
    @State private var genres: [String] = []
    @State private var started = false
    @State private var saveFailed = false

    var body: some View {
        Form {
            Section {
                TextField(defaultTitle, text: $title)
            }
            Section {
                Picker("Source", selection: $sourceKey) {
                    ForEach(sources, id: \.key) { option in
                        Text(verbatim: option.label).tag(option.key)
                    }
                }
                Picker("Genre", selection: $genre) {
                    if source?.genreRequired != true {
                        Text("Any").tag(String?.none)
                    }
                    ForEach(genreChoices, id: \.self) { name in
                        Text(verbatim: name).tag(String?.some(name))
                    }
                }
                if source?.isServer == true {
                    libraryFilters
                }
            } footer: {
                if source?.isServer == false {
                    Text("Addon catalogs can only be filtered by genre.")
                }
            }
            Section {
                Button("Save", action: save)
                    .disabled(!canSave)
                if row != nil {
                    Button("Delete", role: .destructive, action: delete)
                }
            }
        }
        .navigationTitle(row == nil ? tr("New filter row") : tr("Edit filter row"))
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
        .onAppear(perform: start)
        .onChange(of: sourceKey) { old, _ in
            // Genres differ between sources, and an addon catalog takes nothing else.
            if !old.isEmpty {
                genre = nil
                if source?.isServer != true { clearLibraryFilters() }
            }
            Task { await loadGenres() }
        }
    }

    /// The filters only a server applies. A function of its own, so the body stays quick to type-check.
    @ViewBuilder
    private var libraryFilters: some View {
        Picker("From year", selection: $yearFrom) {
            Text("Any").tag(0)
            ForEach(years(from: true), id: \.self) { year in
                Text(verbatim: String(year)).tag(year)
            }
        }
        Picker("To year", selection: $yearTo) {
            Text("Any").tag(0)
            ForEach(years(from: false), id: \.self) { year in
                Text(verbatim: String(year)).tag(year)
            }
        }
        Picker("Watched", selection: $watched) {
            // Tagged with the kit's names for the choices, its filters' English labels.
            Text("Any").tag("Any")
            Text("Unwatched only").tag("Unwatched")
            Text("Watched only").tag("Watched")
        }
        Picker("Minimum rating", selection: $minRating) {
            Text("Any").tag(0.0)
            ForEach(Self.ratings, id: \.self) { rating in
                Text(verbatim: String(format: "%.1f", rating)).tag(rating)
            }
        }
        Picker("Sort by", selection: $sort) {
            Text("Date added").tag("Date added")
            Text("Title").tag("Title")
            Text("Release date").tag("Release date")
            Text("Rating").tag("Rating")
            Text("Random").tag("Random")
        }
        Picker("Order", selection: $descending) {
            Text("Descending").tag(true)
            Text("Ascending").tag(false)
        }
    }

    private var source: FilterRowSourceOption? { sources.first { $0.key == sourceKey } }

    /// The genres to pick from, with the row's own kept when its source no longer lists it.
    private var genreChoices: [String] {
        guard let genre, !genres.contains(genre) else { return genres }
        return [genre] + genres
    }

    /// The name a row left unnamed gets, as on the Android TV: its genre and source.
    private var defaultTitle: String {
        let parts = [genre, source?.label].compactMap { $0 }
        return parts.isEmpty ? tr("Filter rows") : parts.joined(separator: " · ")
    }

    private var canSave: Bool {
        guard let source else { return false }
        return !source.genreRequired || genre != nil
    }

    /// Years newest first, kept on the right side of the other bound, as on the Android TV.
    private func years(from: Bool) -> [Int] {
        let newest = Calendar.current.component(.year, from: Date()) + 1
        return (Self.firstYear...newest).reversed().filter { year in
            if from { return yearTo == 0 || year <= yearTo }
            return yearFrom == 0 || year >= yearFrom
        }
    }

    private func start() {
        guard !started else { return }
        started = true
        sources = store.kit.filterRowSources()
        if let row {
            id = row.id
            title = row.title
            genre = row.genre
            yearFrom = Int(row.yearFrom)
            yearTo = Int(row.yearTo)
            watched = row.watched
            minRating = row.minRating
            sort = row.sort
            descending = row.descending
            sourceKey = row.sourceKey
        } else {
            sourceKey = sources.first?.key ?? ""
        }
    }

    private func clearLibraryFilters() {
        yearFrom = 0
        yearTo = 0
        watched = "Any"
        minRating = 0
        sort = "Date added"
        descending = true
    }

    /// A library's genres are asked of its server; an addon catalog lists its own.
    private func loadGenres() async {
        let key = sourceKey
        guard let option = source else {
            genres = []
            return
        }
        if !option.isServer {
            genres = option.genres
            return
        }
        genres = []
        let loaded = (try? await store.kit.loadFilterRowGenres(sourceKey: key)) ?? []
        if sourceKey == key { genres = loaded }
    }

    private func save() {
        let saved = store.kit.saveFilterRow(
            id: id,
            title: title,
            sourceKey: sourceKey,
            genre: genre,
            yearFrom: Int32(yearFrom),
            yearTo: Int32(yearTo),
            watched: watched,
            minRating: minRating,
            sort: sort,
            descending: descending
        )
        finish(saved)
    }

    private func delete() {
        finish(store.kit.removeFilterRow(id: id))
    }

    private func finish(_ done: Bool) {
        guard done else {
            saveFailed = true
            return
        }
        store.filterRowsChanged()
        onDone()
        dismiss()
    }

    private static let firstYear = 1920
    private static let ratings: [Double] = [5.0, 6.0, 6.5, 7.0, 7.5, 8.0, 8.5, 9.0]
}
