import FetchShared
import SwiftUI

/// The profile's things in one place, as on the Android TV's Library, in its tabs: Watchlist (its
/// Fetch website, Trakt and MDBList watchlists and Simkl's Plan to watch), In progress (what it
/// started on this Apple TV and didn't finish), History (what it watched here) and Lists (every
/// other list). A tab's titles show as a poster grid, by type, watched or not, and in the order
/// picked; each has a menu (details, mark watched, remove), and Select works on several at once.
struct LibraryView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var tab: LibraryTab = .watchlist
    @State private var lists: [LibraryListSummary] = []
    /// The list each list tab shows, by tab.
    @State private var chosen: [LibraryTab: String] = [:]
    @State private var items: [LibraryItemSummary] = []
    @State private var loading = false
    @State private var loaded = false
    @State private var error: String?
    @State private var type = "all"
    @State private var sort = "default"
    @State private var watched = "all"
    /// The service whose lists Manage lists is open for ("fetch", "trakt", "mdblist").
    @State private var managing: ManagedSource?
    /// Select mode: the keys of the titles chosen.
    @State private var selecting = false
    @State private var selection: Set<String> = []
    /// Titles waiting for "Remove" to be confirmed (Simkl's lists clear their history too; and any bulk removal).
    @State private var confirmingRemoval: [LibraryItemSummary] = []
    @State private var actionError: String?
    @State private var busy = false
    /// Select's Add to list or Move to list, waiting for the list to be picked.
    @State private var listAction: ListAction?

    @Environment(\.cardMetrics) private var metrics

    private static let types: [(String, String)] = [("all", "All"), ("movie", "Movies"), ("series", "Shows")]
    private static let sorts: [(String, String)] = [
        ("default", "Provider order"), ("added_desc", "Recently added"), ("added_asc", "First added"),
        ("released_desc", "Newest releases"), ("released_asc", "Oldest releases"),
        ("title_asc", "Title A–Z"), ("title_desc", "Title Z–A"),
    ]
    private static let watchedChoices: [(String, String)] = [("all", "All"), ("watched", "Watched"), ("unwatched", "Unwatched")]

    /// Pairing, a tracker connecting or going, another profile, an addon change: the lists are read again.
    private var reloadKey: String {
        "\(store.addonsVersion)-\(store.isPaired)-\(store.currentSlot)-\(store.traktConnected)-\(store.simklConnected)-\(store.mdbListConnected)"
    }

    /// The lists [tab] offers to choose from: its watchlists, or every other list.
    private func lists(of tab: LibraryTab) -> [LibraryListSummary] {
        switch tab {
        case .watchlist: lists.filter { $0.watchlist }
        case .lists: lists.filter { !$0.watchlist && $0.source != "history" }
        case .inProgress, .history: []
        }
    }

    /// The list the open tab shows.
    private var current: LibraryListSummary? {
        switch tab {
        case .inProgress: LibraryListSummary(source: "in_progress", id: "in_progress", name: "", watchlist: false)
        case .history: LibraryListSummary(source: "history", id: "history", name: "", watchlist: false)
        case .watchlist, .lists:
            lists(of: tab).first { $0.key == chosen[tab] } ?? lists(of: tab).first
        }
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 32) {
                    tabRow
                    let choices = lists(of: tab)
                    if choices.count > 1 {
                        listRow(choices)
                    }
                    if selecting {
                        selectionBar
                    } else {
                        filterRow
                    }
                    if let actionError {
                        Text(verbatim: actionError).foregroundStyle(.red)
                    }
                    grid
                }
                .padding(.horizontal, 64)
            }
            .onAppear {
                // Back from a title's page (a watchlist change there) or another tab: read again.
                if loaded { Task { await loadLists() } }
            }
            .fetchRoutes($path)
        }
        .task(id: reloadKey) { await loadLists() }
        .onChange(of: tab) { _, _ in
            selecting = false
            selection = []
            items = []
            // The history and what is in progress have no order of their own beyond when titles were watched.
            if (tab == .history || tab == .inProgress) && sort == "default" { sort = "added_desc" }
            Task { await loadItems() }
        }
        .sheet(item: $managing) { managed in
            ManageListsView(source: managed.id) { Task { await loadLists() } }
        }
        .confirmationDialog(
            tr(listAction == .move ? "Move to list" : "Add to list"),
            isPresented: Binding(get: { listAction != nil }, set: { if !$0 { listAction = nil } }),
            titleVisibility: .visible
        ) {
            ForEach(targetLists, id: \.key) { target in
                Button {
                    let action = listAction
                    let titles = arranged.filter { selection.contains($0.key) }
                    listAction = nil
                    Task { await put(titles, on: target, moving: action == .move) }
                } label: {
                    Text(verbatim: name(of: target))
                }
            }
            Button(tr("Cancel"), role: .cancel) {}
        }
        .alert(
            removalTitle,
            isPresented: Binding(get: { !confirmingRemoval.isEmpty }, set: { if !$0 { confirmingRemoval = [] } })
        ) {
            Button(tr("Remove"), role: .destructive) {
                let titles = confirmingRemoval
                confirmingRemoval = []
                Task { await remove(titles) }
            }
            Button(tr("Cancel"), role: .cancel) {}
        } message: {
            Text(verbatim: removalMessage)
        }
    }

    // MARK: - Rows above the grid

    private var tabRow: some View {
        HStack(spacing: 24) {
            ForEach(LibraryTab.allCases, id: \.self) { candidate in
                Button {
                    tab = candidate
                } label: {
                    Text(tr(candidate.title)).fontWeight(candidate == tab ? .bold : .regular)
                }
            }
            // Upcoming opens its own page on the Android TV; here that is the Calendar tab.
            Button("Upcoming") { store.tab = .calendar }
            Spacer(minLength: 24)
            manageButton
            // The profile's watch statistics: the website's while paired, else worked out here
            // from its watch history (StatsView says which), as the Android TV's Library header has it.
            NavigationLink(value: Route.stats) { Text("Stats") }
        }
        .padding(.top, 20)
    }

    private func listRow(_ choices: [LibraryListSummary]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 24) {
                ForEach(choices, id: \.key) { list in
                    Button {
                        guard list.key != current?.key else { return }
                        chosen[tab] = list.key
                        selection = []
                        Task { await loadItems() }
                    } label: {
                        Text(verbatim: name(of: list)).fontWeight(list.key == current?.key ? .bold : .regular)
                    }
                }
            }
            .padding(.vertical, 12)
        }
    }

    private var filterRow: some View {
        HStack(spacing: 24) {
            choiceMenu("Type", Self.types, $type)
            choiceMenu("Sort", Self.sorts, $sort)
            choiceMenu("Watched", Self.watchedChoices, $watched)
            if !items.isEmpty {
                Button("Select") {
                    selecting = true
                    selection = []
                }
            }
        }
    }

    /// Select mode's actions, as the Android TV's selection bar: on every title chosen.
    private var selectionBar: some View {
        let shown = arranged
        let chosenItems = shown.filter { selection.contains($0.key) }
        return HStack(spacing: 24) {
            Text(verbatim: "\(chosenItems.count)/\(shown.count)").foregroundStyle(.secondary)
            Button("Select all") { selection = Set(shown.map(\.key)) }
            Button("Clear") { selection = [] }
            if canRemove {
                Button("Remove") { confirmingRemoval = chosenItems }
                    .disabled(chosenItems.isEmpty || busy)
            }
            Button("Mark watched") { Task { await mark(chosenItems, watched: true) } }
                .disabled(chosenItems.isEmpty || busy)
            if !targetLists.isEmpty {
                if canMove {
                    Button("Move to list") { listAction = .move }
                        .disabled(chosenItems.isEmpty || busy)
                }
                Button("Add to list") { listAction = .add }
                    .disabled(chosenItems.isEmpty || busy)
            }
            Button("Done") {
                selecting = false
                selection = []
            }
        }
    }

    // MARK: - The grid

    private var arranged: [LibraryItemSummary] {
        store.kit.arrangeLibrary(items: items, type: type, sort: sort, watched: watched)
    }

    @ViewBuilder
    private var grid: some View {
        let shown = arranged
        if loading && items.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        } else if let error {
            MessageView(message: error) { Task { await loadItems() } }
        } else if shown.isEmpty {
            emptyState
        } else if tab == .history && (sort == "added_desc" || sort == "default") {
            // The history by month, newest first, as the Android TV's History tab.
            VStack(alignment: .leading, spacing: 40) {
                ForEach(Self.months(of: shown), id: \.start) { month in
                    Text(verbatim: Self.monthFormatter.string(from: month.start)).font(.title3)
                    LazyVGrid(columns: metrics.gridColumns, spacing: 56) {
                        ForEach(month.items, id: \.key) { item in
                            card(item)
                        }
                    }
                }
            }
        } else {
            LazyVGrid(columns: metrics.gridColumns, spacing: 56) {
                ForEach(shown, id: \.key) { item in
                    card(item)
                }
            }
        }
    }

    /// [items] (newest first) in runs by the month they were watched, in this Apple TV's time zone.
    static func months(of items: [LibraryItemSummary]) -> [(start: Date, items: [LibraryItemSummary])] {
        let calendar = Calendar.current
        var months: [(start: Date, items: [LibraryItemSummary])] = []
        for item in items {
            let date = Date(timeIntervalSince1970: TimeInterval(item.addedAt) / 1000)
            let start = calendar.dateInterval(of: .month, for: date)?.start ?? date
            if let last = months.indices.last, months[last].start == start {
                months[last].items.append(item)
            } else {
                months.append((start, [item]))
            }
        }
        return months
    }

    /// "December 2026", in the app's language.
    private static let monthFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate("yMMMM")
        return formatter
    }()

    @ViewBuilder
    private var emptyState: some View {
        if !items.isEmpty {
            MessageView(message: "Nothing matches these filters")
        } else {
            switch tab {
            case .inProgress:
                emptyMessage("Nothing in progress", "Movies and episodes you’ve started and not finished show up here.")
            case .history:
                emptyMessage("Nothing watched yet", "What you finish, and what your tracking service marks as watched, shows up here by month.")
            case .lists where lists(of: .lists).isEmpty:
                emptyMessage("No lists yet", "Lists you make here or on your tracking service show up on this tab. Your watchlist has its own tab.")
            default:
                MessageView(message: "No items available")
            }
        }
    }

    private func emptyMessage(_ title: String, _ subtitle: String) -> some View {
        VStack(spacing: 12) {
            Text(tr(title)).font(.title3)
            Text(tr(subtitle)).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(60)
    }

    private func card(_ item: LibraryItemSummary) -> some View {
        let isChosen = selection.contains(item.key)
        return VStack(alignment: .leading, spacing: 10) {
            Button {
                if selecting {
                    if isChosen { selection.remove(item.key) } else { selection.insert(item.key) }
                } else {
                    path.append(Route.detail(type: item.type, id: item.id, name: item.name))
                }
            } label: {
                ZStack(alignment: .bottom) {
                    PosterLabel(name: item.name, poster: item.poster, overlaid: true)
                    if item.progress > 0 {
                        ProgressView(value: item.progress).tint(.red).padding(10)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if selecting {
                        Image(systemName: isChosen ? "checkmark.circle.fill" : "circle")
                            .font(.title2)
                            .foregroundStyle(isChosen ? Color.accentColor : Color.white)
                            .shadow(radius: 4)
                            .padding(12)
                    }
                }
                .cardPicture()
            }
            .posterButton()
            .accessibilityLabel(item.name)
            .accessibilityValue(CardSpeech.value(caption(item)))
            .accessibilityAddTraits(selecting && isChosen ? .isSelected : [])
            .contextMenu { menu(item) }
            if let caption = caption(item) {
                Text(verbatim: caption).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    .frame(width: metrics.posterWidth, alignment: .leading)
            }
        }
    }

    /// The episode for a show in progress or in the history ("S1 E2"), and how far in.
    private func caption(_ item: LibraryItemSummary) -> String? {
        var parts: [String] = []
        if item.season > 0 && item.episode > 0 { parts.append("S\(item.season) E\(item.episode)") }
        if item.progress > 0 { parts.append("\(Int((item.progress * 100).rounded()))%") }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// A title's own actions, as the Android TV's poster menu in the Library.
    @ViewBuilder
    private func menu(_ item: LibraryItemSummary) -> some View {
        Button("Go to details") { path.append(Route.detail(type: item.type, id: item.id, name: item.name)) }
        if item.watched {
            Button("Mark as unwatched") { Task { await mark([item], watched: false) } }
        } else {
            Button("Mark as watched") { Task { await mark([item], watched: true) } }
        }
        if canRemove {
            Button("Remove", role: .destructive) {
                if current?.source == "simkl" {
                    confirmingRemoval = [item]
                } else {
                    Task { await remove([item]) }
                }
            }
        }
    }

    /// Whether titles can be taken off the open list here (not the history, nor MDBList's dynamic lists, which say so when tried).
    private var canRemove: Bool {
        guard let current else { return false }
        return current.source != "history"
    }

    /// Whether Move to list can take titles off the open list: not In progress or the history,
    /// nor Simkl's lists, whose removal asks first one title at a time (as the Android TV skips it).
    private var canMove: Bool {
        guard let current else { return false }
        return !["history", "in_progress", "simkl"].contains(current.source)
    }

    /// The lists Add to list and Move to list can put titles on: the website's, Trakt's and
    /// MDBList's, and Simkl's Plan to watch; not the open one.
    private var targetLists: [LibraryListSummary] {
        lists.filter { list in
            list.key != current?.key && (["fetch", "trakt", "mdblist"].contains(list.source) || (list.source == "simkl" && list.id == "plantowatch"))
        }
    }

    private var removalTitle: String {
        if confirmingRemoval.count == 1, let only = confirmingRemoval.first { return tr("Remove %@?", only.name) }
        return tr("Remove")
    }

    private var removalMessage: String {
        guard let current else { return "" }
        let place = current.source == "in_progress" ? tr("Continue Watching") : name(of: current)
        if current.source == "simkl" {
            return tr("Removing “%@” from %@ will also clear its %@ there. This can’t be undone.",
                      confirmingRemoval.map(\.name).joined(separator: ", "), "Simkl", tr("watched history and rating"))
        }
        return tr("They leave %@. Titles your tracking service wants confirmed one at a time are left as they are.", place)
    }

    // MARK: - Actions

    private func remove(_ titles: [LibraryItemSummary]) async {
        guard let list = current, !titles.isEmpty else { return }
        busy = true
        actionError = nil
        defer { busy = false }
        var failures: [String] = []
        for title in titles {
            do {
                try await store.kit.removeFromLibrary(source: list.source, listId: list.id, type: title.type, id: title.id, name: title.name)
            } catch is CancellationError {
                return
            } catch {
                failures.append(error.localizedDescription)
            }
        }
        actionError = failureMessage(failures, of: titles.count)
        selection.subtract(titles.map(\.key))
        if list.source == "in_progress" { store.refreshProgress() }
        await loadItems()
    }

    /// Puts [titles] on [target], then takes them off the open list when [moving], one at a time.
    private func put(_ titles: [LibraryItemSummary], on target: LibraryListSummary, moving: Bool) async {
        guard !titles.isEmpty else { return }
        let from = current
        busy = true
        actionError = nil
        defer { busy = false }
        var failures: [String] = []
        for title in titles {
            do {
                try await store.kit.addToLibrary(source: target.source, listId: target.id, type: title.type, id: title.id, name: title.name)
                if moving, let from {
                    try await store.kit.removeFromLibrary(source: from.source, listId: from.id, type: title.type, id: title.id, name: title.name)
                }
            } catch is CancellationError {
                return
            } catch {
                failures.append(error.localizedDescription)
            }
        }
        actionError = failureMessage(failures, of: titles.count)
        if moving { selection.subtract(titles.map(\.key)) }
        await loadItems()
    }

    private func mark(_ titles: [LibraryItemSummary], watched: Bool) async {
        guard !titles.isEmpty else { return }
        busy = true
        actionError = nil
        defer { busy = false }
        var failures: [String] = []
        for title in titles {
            do {
                try await store.kit.markLibraryWatched(type: title.type, id: title.id, watched: watched)
            } catch is CancellationError {
                return
            } catch {
                failures.append(error.localizedDescription)
            }
        }
        actionError = failureMessage(failures, of: titles.count)
        store.refreshProgress()
        await loadItems()
    }

    /// The first title's error, with how many of the titles it hit ("2/5") when several were changed.
    private func failureMessage(_ failures: [String], of count: Int) -> String? {
        guard let first = failures.first else { return nil }
        return count == 1 ? first : "\(first) (\(failures.count)/\(count))"
    }

    // MARK: - Menus and names

    /// Manage lists, as on the Android TV: for the website, Trakt or MDBList, whichever is
    /// connected (a menu of them when several are).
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
                        Text(verbatim: source == "local" ? tr("This Apple TV") : source == "fetch" ? "Fetch" : source == "trakt" ? "Trakt" : "MDBList")
                    }
                }
            } label: {
                Text("Manage lists")
            }
        }
    }

    /// The Library sources whose lists can be managed now: this Apple TV's own lists for a profile with no website account,
    /// the website while paired, Trakt and MDBList while connected.
    private var manageableSources: [String] {
        var sources: [String] = []
        // A profile with no website account keeps its own lists here, as the Android TV's local library.
        if store.kit.usesLocalLists() { sources.append("local") }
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

    // MARK: - Loading

    private func loadLists() async {
        guard let loaded = try? await store.kit.loadLibraryLists() else {
            // Nothing to choose from (the lists couldn't be read): the tabs that need none still load.
            await loadItems()
            return
        }
        lists = loaded
        self.loaded = true
        await loadItems()
    }

    private func loadItems() async {
        guard let list = current else {
            items = []
            error = nil
            return
        }
        let key = list.key
        loading = true
        error = nil
        defer { loading = false }
        do {
            let found = try await store.kit.loadLibraryItems(source: list.source, listId: list.id)
            guard key == current?.key else { return }
            items = found
            selection.formIntersection(found.map(\.key))
        } catch is CancellationError {
            return
        } catch {
            items = []
            self.error = error.localizedDescription
        }
    }
}

/// The Library's tabs, in the Android TV's order (`LibraryTab`).
enum LibraryTab: CaseIterable {
    case watchlist, inProgress, history, lists

    /// Its name, in the Android TV app's English.
    var title: String {
        switch self {
        case .watchlist: "Watchlist"
        case .inProgress: "In progress"
        case .history: "History"
        case .lists: "Lists"
        }
    }
}

/// Select's list actions.
private enum ListAction {
    case add, move
}

/// A service whose lists Manage lists shows, by its Library source ("fetch", "trakt", "mdblist").
private struct ManagedSource: Identifiable {
    let id: String
}

extension LibraryListSummary {
    /// One key for a list across its sources.
    var key: String { "\(source)|\(id)" }
}

extension LibraryItemSummary {
    /// One key for a title in a list.
    var key: String { "\(type)|\(id)" }
}
