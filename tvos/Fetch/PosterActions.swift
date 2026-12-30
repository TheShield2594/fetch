import FetchShared
import SwiftUI

// A poster's long-press options, as the Android TV's PosterOptionsDialog: Go to details, the
// profile's watchlists and lists, Mark as watched, Rate (with Trakt or Simkl connected) and,
// on an addon's suggestion, Not interested. Home, a catalog's page, Discover and (track E)
// Search use it on their cards:
//
//     PosterCard(...) { open(meta) }
//         .posterActions(meta, notInterested: true)
//
// `notInterested` offers Not interested (an addon's suggestion; leave it false on the profile's
// own lists, its library, a media server's titles), which hides the title for the profile
// (`AddonStore.notInterested`) and then calls `onNotInterested`, if given. A Simple profile's
// cards get no options, as on the Android TV.

extension View {
    /// The title's long-press options (see the top of PosterActions.swift).
    func posterActions(_ meta: MetaSummary, notInterested: Bool = false, onNotInterested: (() -> Void)? = nil) -> some View {
        modifier(PosterActions(meta: meta, notInterested: notInterested, onNotInterested: onNotInterested))
    }
}

/// The sheets a poster's options open.
private enum PosterSheet: String, Identifiable {
    case lists, rating, limits
    var id: String { rawValue }
}

private struct PosterActions: ViewModifier {
    let meta: MetaSummary
    let notInterested: Bool
    let onNotInterested: (() -> Void)?

    @EnvironmentObject private var store: AddonStore
    @Environment(\.openRoute) private var openRoute
    @State private var sheet: PosterSheet?
    /// A mark that didn't go through, and why.
    @State private var failure: String?

    func body(content: Content) -> some View {
        if store.isSimple {
            content
        } else {
            content
                .contextMenu { menu }
                .sheet(item: $sheet) { sheet in
                    switch sheet {
                    case .lists: TitleListsSheet(type: meta.type, id: meta.id, name: meta.name)
                    case .rating: RatingSheet(type: meta.type, id: meta.id, name: meta.name)
                    case .limits: TitleApprovalSheet(title: meta)
                    }
                }
                .alert(failure ?? "", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                    Button("OK") {}
                }
        }
    }

    @ViewBuilder
    private var menu: some View {
        if let openRoute {
            Button(tr("Go to details")) { openRoute(.detail(type: meta.type, id: meta.id, name: meta.name)) }
        }
        if store.isPaired || store.traktConnected || store.mdbListConnected {
            Button(tr("Manage lists")) { sheet = .lists }
        }
        let watched = store.kit.titleWatched(type: meta.type, id: meta.id)
        Button(watched ? tr("Mark as unwatched") : tr("Mark as watched")) {
            Task {
                do {
                    _ = try await store.kit.markTitleWatched(type: meta.type, id: meta.id, watched: !watched)
                    store.refreshProgress()
                } catch is CancellationError {
                } catch {
                    failure = error.localizedDescription
                }
            }
        }
        if !store.kit.ratingProviders.isEmpty {
            Button(tr("Rate")) { sheet = .rating }
        }
        // On the main profile, whose PIN opened it: which kids profiles may always see the title.
        if !store.kit.titleApprovals(id: meta.id).isEmpty {
            Button("Parental limits for this title") { sheet = .limits }
        }
        if notInterested {
            Button("Not interested") {
                store.notInterested(meta)
                onNotInterested?()
            }
        }
    }
}

/// "Trakt", "Simkl" or "Trakt and Simkl", as the Android TV's rating picker names them.
func ratingProviderNames(_ providers: [String]) -> String {
    switch providers.count {
    case 0: return ""
    case 1: return providers[0]
    default: return tr("%@ and %@", providers[0], providers[1])
    }
}

/// Rates a title 1 to 10 on Trakt and Simkl, or takes the rating off, as the Android TV's
/// RatingPickerDialog: two rows of five, the current rating marked.
struct RatingSheet: View {
    let type: String
    let id: String
    let name: String
    /// Told the new rating (0: removed) once it's saved.
    var changed: (Int) -> Void = { _ in }

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var current: TitleRatingSummary?
    @State private var busy = false
    @State private var message: String?
    /// Goes up with each failure, so VoiceOver says the same words again.
    @State private var failures = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 32) {
            Text(tr("Rate %@", name)).font(.title2.bold())
            Text(subtitle).foregroundStyle(.secondary)
            ForEach([1, 6], id: \.self) { start in
                HStack(spacing: 24) {
                    ForEach(start..<(start + 5), id: \.self) { score in
                        Button {
                            Task { await rate(score) }
                        } label: {
                            Text(verbatim: "\(score)").font(.title3.bold()).frame(width: 90)
                        }
                        .tint(score == Int(current?.rating ?? 0) ? Color.white : nil)
                        .accessibilityLabel(tr("%@ out of 10", "\(score)"))
                        .disabled(busy || current == nil)
                    }
                }
            }
            if let current, current.rating > 0 {
                Button(tr("Remove rating")) { Task { await rate(0) } }
                    .disabled(busy)
            }
            if let message {
                Text(message).foregroundStyle(.secondary)
                    .announced(message, count: failures)
            } else if current == nil {
                ProgressView()
            }
        }
        .padding(80)
        .task { await load() }
    }

    private var subtitle: String {
        let names = ratingProviderNames(current.map { $0.providers } ?? store.kit.ratingProviders)
        if let current, current.rating > 0 {
            return tr("You rated it %@/10. Sent to %@.", "\(current.rating)", names)
        }
        return tr("Out of 10. Sent to %@.", names)
    }

    private func load() async {
        do {
            current = try await store.kit.loadTitleRating(type: type, id: id)
        } catch is CancellationError {
            return
        } catch {
            // Not read: rating still works, from nothing.
            current = TitleRatingSummary(rating: 0, providers: store.kit.ratingProviders)
            message = tr(error.localizedDescription)
            failures += 1
        }
    }

    private func rate(_ score: Int) async {
        busy = true
        defer { busy = false }
        do {
            current = try await store.kit.rate(type: type, id: id, name: name, rating: score)
            changed(score)
            message = score > 0 ? tr("Rated %@/10", "\(score)") : tr("Rating removed")
            // Longer with VoiceOver, so the result is heard before the sheet goes.
            try? await Task.sleep(nanoseconds: UIAccessibility.isVoiceOverRunning ? 4_000_000_000 : 800_000_000)
            dismiss()
        } catch is CancellationError {
            return
        } catch {
            message = tr(error.localizedDescription)
            failures += 1
        }
    }
}

/// A title's place on the profile's watchlists and lists (the Fetch website while paired,
/// Trakt and MDBList while connected), from a poster: the Android TV's list picker.
struct TitleListsSheet: View {
    let type: String
    let id: String
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var meta: MetaDetail?
    @State private var fetch: ListMembership?
    @State private var trakt: ListMembership?
    @State private var mdbList: ListMembership?
    @State private var loaded = false
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                if let meta {
                    if let fetch { section(.fetch, fetch, meta) }
                    if let trakt { section(.trakt, trakt, meta) }
                    if let mdbList { section(.mdblist, mdbList, meta) }
                    if loaded && fetch == nil && trakt == nil && mdbList == nil {
                        Text(tr("Failed to load lists")).foregroundStyle(.secondary)
                    }
                }
                if !loaded && error == nil {
                    ProgressView()
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
            }
            .announced(error)
            .navigationTitle(Text(verbatim: name))
        }
        .task { await load() }
    }

    private func section(_ service: ListService, _ membership: ListMembership, _ meta: MetaDetail) -> some View {
        Section {
            toggleRow(service == .fetch ? tr("Watchlist") : tr("%@ Watchlist", service.name), on: membership.watchlisted) {
                try await watchlist(service, meta, on: !membership.watchlisted)
            }
            ForEach(membership.lists, id: \.key) { list in
                toggleRow(list.name, on: list.contains) {
                    try await listed(service, meta, list: list)
                }
            }
        } header: {
            Text(verbatim: service.name)
        }
    }

    private func toggleRow(_ title: String, on: Bool, apply: @escaping () async throws -> Void) -> some View {
        TickRow(on: on) {
            Task {
                busy = true
                error = nil
                defer { busy = false }
                do {
                    try await apply()
                } catch is CancellationError {
                } catch {
                    self.error = error.localizedDescription
                }
            }
        } content: {
            Text(verbatim: title)
        }
        .disabled(busy)
    }

    private func watchlist(_ service: ListService, _ meta: MetaDetail, on: Bool) async throws {
        switch service {
        case .fetch: fetch = try await store.kit.watchlistOnFetch(meta, on: on)
        case .trakt: trakt = try await store.kit.watchlistOnTrakt(meta, on: on)
        case .mdblist: mdbList = try await store.kit.watchlistOnMdbList(meta, on: on)
        }
    }

    private func listed(_ service: ListService, _ meta: MetaDetail, list: ListChoice) async throws {
        switch service {
        case .fetch: fetch = try await store.kit.listOnFetch(meta, listKey: list.key, on: !list.contains)
        case .trakt: trakt = try await store.kit.listOnTrakt(meta, listId: list.id, on: !list.contains)
        case .mdblist: mdbList = try await store.kit.listOnMdbList(meta, listId: list.id, on: !list.contains)
        }
    }

    /// The title first (the lists go by its IMDb id), then each service; one that fails is left out.
    private func load() async {
        do {
            let loadedMeta = try await store.kit.loadMeta(type: type, id: id)
            meta = loadedMeta
            if store.isPaired { fetch = try? await store.kit.loadFetchMembership(loadedMeta) }
            if store.traktConnected, loadedMeta.imdbId != nil { trakt = try? await store.kit.loadTraktMembership(id: loadedMeta.id) }
            if store.mdbListConnected, loadedMeta.imdbId != nil { mdbList = try? await store.kit.loadMdbListMembership(loadedMeta) }
            loaded = true
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
