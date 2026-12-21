import FetchShared
import SwiftUI

/// A studio's or network's titles on TMDB, opened from a title page's "Network" or "Production"
/// names, as the Android TV's TmdbEntityBrowseScreen: rows of its movies and shows, most popular
/// and best rated (a network's shows only). Needs the profile's TMDB key.
struct CompanyView: View {
    let kind: String
    let id: Int
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var rows: [CompanyRow] = []
    @State private var loaded = false
    @State private var error: String?

    private struct CompanyRow: Identifiable {
        let movies: Bool
        let topRated: Bool
        var items: [MetaSummary] = []
        var id: String { "\(movies)-\(topRated)" }
    }

    private var company: CompanySummary {
        CompanySummary(kind: kind, tmdbId: Int32(id), name: name, logo: nil)
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 40) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(verbatim: name).font(.largeTitle.bold())
                    Text(company.isNetwork ? tr("Network") : tr("Production Company")).foregroundStyle(.secondary)
                }
                ForEach(rows.filter { !$0.items.isEmpty }) { row in
                    PosterRow(title: rowTitle(row), items: row.items) { meta in
                        PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo) {
                            if let openRoute { openRoute(.detail(type: meta.type, id: meta.id, name: meta.name)) }
                        }
                        .posterActions(meta)
                    }
                }
                if let error {
                    MessageView(message: error) { Task { await load() } }
                } else if !loaded {
                    ProgressView().frame(maxWidth: .infinity).padding(60)
                } else if rows.allSatisfy({ $0.items.isEmpty }) {
                    VStack(spacing: 12) {
                        Text(tr("No titles found")).font(.title3.bold())
                        Text(tr("TMDB does not currently have browseable titles for this selection.")).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(60)
                }
            }
            .padding(60)
        }
        .task { await load() }
    }

    @Environment(\.openRoute) private var openRoute

    /// "Movie • Popular", as the Android TV names its rows.
    private func rowTitle(_ row: CompanyRow) -> String {
        "\(row.movies ? tr("Movie") : tr("Series")) • \(row.topRated ? tr("Top Rated") : tr("Popular"))"
    }

    /// Each row on its own; one that fails is left out, and only all failing says so.
    private func load() async {
        error = nil
        let shapes: [(Bool, Bool)] = company.isNetwork
            ? [(false, false), (false, true)]
            : [(true, false), (true, true), (false, false), (false, true)]
        var loadedRows: [CompanyRow] = []
        var failure: String?
        for (movies, topRated) in shapes {
            do {
                let page = try await store.kit.loadCompanyPage(company, movies: movies, topRated: topRated, page: 1)
                loadedRows.append(CompanyRow(movies: movies, topRated: topRated, items: page.items))
            } catch is CancellationError {
                return
            } catch {
                failure = error.localizedDescription
            }
        }
        rows = loadedRows
        loaded = true
        if loadedRows.isEmpty, let failure {
            error = tr(failure)
        }
    }
}
