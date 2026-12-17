import FetchShared
import SwiftUI

/// The profile's lists in one place, as on the Android TV's Library: its Fetch website lists
/// (watchlist first), its Trakt and MDBList watchlists and lists, and its watch history here.
/// A list's titles show as a poster grid, by type, watched or not, and in the order picked.
struct LibraryView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var lists: [LibraryListSummary] = []
    @State private var selected: String?
    @State private var items: [LibraryItemSummary] = []
    @State private var loading = false
    @State private var error: String?
    @State private var type = "all"
    @State private var sort = "default"
    @State private var watched = "all"
    /// The service whose lists Manage lists is open for ("trakt", "mdblist").
    @State private var managing: ManagedSource?

    private let columns = Array(repeating: GridItem(.fixed(220), spacing: 48), count: 6)

    private static let types: [(String, String)] = [("all", "All"), ("movie", "Movies"), ("series", "Shows")]
    private static let sorts: [(String, String)] = [
        ("default", "Provider order"), ("added_desc", "Recently added"), ("added_asc", "First added"),
        ("released_desc", "Newest releases"), ("released_asc", "Oldest releases"),
        ("title_asc", "Title A–Z"), ("title_desc", "Title Z–A"),
    ]
    private static let watchedChoices: [(String, String)] = [("all", "All"), ("watched", "Watched"), ("unwatched", "Unwatched")]

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 40) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 24) {
                            ForEach(lists, id: \.key) { list in
                                Button {
                                    select(list)
                                } label: {
                                    Text(verbatim: name(of: list))
                                        .fontWeight(list.key == selected ? .bold : .regular)
                                }
                            }
                        }
                        .padding(.vertical, 20)
                    }
                    HStack(spacing: 24) {
                        choiceMenu("Type", Self.types, $type)
                        choiceMenu("Sort", Self.sorts, $sort)
                        choiceMenu("Watched", Self.watchedChoices, $watched)
                        manageButton
                        // The website's stats page, as the Android TV's Library header has it.
                        if store.isPaired {
                            NavigationLink(value: Route.stats) { Text("Stats") }
                        }
                    }
                    let shown = store.kit.arrangeLibrary(items: items, type: type, sort: sort, watched: watched)
                    if loading && items.isEmpty {
                        ProgressView().frame(maxWidth: .infinity).padding(60)
                    } else if let error {
                        MessageView(message: error) { Task { await loadItems() } }
                    } else if shown.isEmpty {
                        MessageView(message: "No items available")
                    } else {
                        LazyVGrid(columns: columns, spacing: 56) {
                            ForEach(Array(shown.enumerated()), id: \.offset) { _, item in
                                NavigationLink(value: Route.detail(type: item.type, id: item.id, name: item.name)) {
                                    PosterLabel(name: item.name, poster: item.poster)
                                }
                                .buttonStyle(.card)
                            }
                        }
                    }
                }
                .padding(.horizontal, 64)
            }
            .fetchRoutes($path)
        }
        .task(id: "\(store.addonsVersion)-\(store.traktConnected)-\(store.mdbListConnected)") { await loadLists() }
        .sheet(item: $managing) { managed in
            ManageListsView(source: managed.id) { Task { await loadLists() } }
        }
    }

    /// Manage lists, as on the Android TV: for Trakt or MDBList, whichever is connected (a menu
    /// of both when both are).
    @ViewBuilder
    private var manageButton: some View {
        let services = manageableSources
        if services.count == 1, let only = services.first {
            Button("Manage lists") { managing = ManagedSource(id: only) }
        } else if services.count > 1 {
            Menu {
                ForEach(services, id: \.self) { source in
                    Button {
                        managing = ManagedSource(id: source)
                    } label: {
                        Text(verbatim: source == "fetch" ? "Fetch" : source == "trakt" ? "Trakt" : "MDBList")
                    }
                }
            } label: {
                Text("Manage lists")
            }
        }
    }

    /// The Library sources whose lists can be managed now: Trakt and MDBList, while connected.
    private var manageableSources: [String] {
        var sources: [String] = []
        if store.isPaired { sources.append("fetch") }
        if store.traktConnected { sources.append("trakt") }
        if store.mdbListConnected { sources.append("mdblist") }
        return sources
    }

    private func choiceMenu(_ title: String, _ choices: [(String, String)], _ value: Binding<String>) -> some View {
        Menu {
            ForEach(choices, id: \.0) { choice in
                Button {
                    value.wrappedValue = choice.0
                } label: {
                    if choice.0 == value.wrappedValue {
                        Label(tr(choice.1), systemImage: "checkmark")
                    } else {
                        Text(tr(choice.1))
                    }
                }
            }
        } label: {
            let current = choices.first { $0.0 == value.wrappedValue }?.1 ?? ""
            Text(verbatim: "\(tr(title)): \(tr(current))")
        }
    }

    private func name(of list: LibraryListSummary) -> String {
        switch list.source {
        case "history": tr("Watch history")
        // Simkl's lists are named by status ("Plan to watch"), in the app's language.
        case "simkl": "\(tr(list.name)) · Simkl"
        default: list.name
        }
    }

    private func select(_ list: LibraryListSummary) {
        guard list.key != selected else { return }
        selected = list.key
        // The history has no order of its own beyond when titles were watched.
        if list.source == "history" && sort == "default" { sort = "added_desc" }
        Task { await loadItems() }
    }

    private func loadLists() async {
        guard let loaded = try? await store.kit.loadLibraryLists() else { return }
        lists = loaded
        if selected == nil || !loaded.contains(where: { $0.key == selected }) {
            selected = loaded.first?.key
        }
        await loadItems()
    }

    private func loadItems() async {
        guard let list = lists.first(where: { $0.key == selected }) else { return }
        loading = true
        error = nil
        defer { loading = false }
        do {
            let loaded = try await store.kit.loadLibraryItems(source: list.source, listId: list.id)
            guard list.key == selected else { return }
            items = loaded
        } catch is CancellationError {
            return
        } catch {
            items = []
            self.error = error.localizedDescription
        }
    }
}

/// A service whose lists Manage lists shows, by its Library source ("trakt", "mdblist").
private struct ManagedSource: Identifiable {
    let id: String
}

extension LibraryListSummary {
    /// One key for a list across its sources.
    var key: String { "\(source)|\(id)" }
}
