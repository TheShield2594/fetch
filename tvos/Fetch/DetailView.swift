import FetchShared
import SwiftUI

/// A movie or show: backdrop, details, Play or Continue, and a show's seasons and episodes.
struct DetailView: View {
    let type: String
    let id: String
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var meta: MetaDetail?
    @State private var error: String?
    @State private var season = 0

    var body: some View {
        ZStack(alignment: .topLeading) {
            if let background = meta?.background {
                RemoteImage(url: background, placeholder: "")
                    .ignoresSafeArea()
                    .overlay(LinearGradient(colors: [.black.opacity(0.95), .black.opacity(0.6)], startPoint: .leading, endPoint: .trailing))
                    .ignoresSafeArea()
            }
            if let meta {
                content(meta)
            } else if let error {
                MessageView(message: error) { Task { await load() } }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task { await load() }
        .onAppear { store.refreshProgress() }
    }

    private func content(_ meta: MetaDetail) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 32) {
                Text(meta.name).font(.largeTitle.bold())
                Text(facts(meta)).foregroundStyle(.secondary)
                if let overview = meta.overview {
                    Text(overview).frame(maxWidth: 1100, alignment: .leading).lineLimit(6)
                }
                actions(meta)
                if meta.isSeries {
                    seasons(meta)
                }
            }
            .padding(60)
        }
    }

    private func facts(_ meta: MetaDetail) -> String {
        var parts: [String] = []
        if let year = meta.releaseInfo { parts.append(year) }
        if let runtime = meta.runtime { parts.append(runtime) }
        if let rating = meta.imdbRating { parts.append("IMDb \(rating)") }
        parts.append(contentsOf: meta.genres.prefix(3))
        return parts.joined(separator: " · ")
    }

    /// Play, or Continue where Continue Watching says, as on the TV.
    @ViewBuilder
    private func actions(_ meta: MetaDetail) -> some View {
        let progress = store.continueWatching.first { $0.contentId == meta.id }
        HStack(spacing: 30) {
            if let progress {
                NavigationLink(value: Route.sources(meta, videoId: progress.videoId, title: title(meta, progress))) {
                    Label(progress.upNext ? "Play \(episodeTag(progress))" : "Continue \(episodeTag(progress))".trimmingCharacters(in: .whitespaces), systemImage: "play.fill")
                }
            }
            if !meta.isSeries {
                NavigationLink(value: Route.sources(meta, videoId: meta.id, title: meta.name)) {
                    Label(progress == nil ? "Play" : "Sources", systemImage: progress == nil ? "play.fill" : "list.bullet")
                }
            }
        }
    }

    private func episodeTag(_ item: ProgressSummary) -> String {
        item.season > 0 ? "S\(item.season) E\(item.episode)" : ""
    }

    private func title(_ meta: MetaDetail, _ item: ProgressSummary) -> String {
        guard item.season > 0 else { return meta.name }
        return "\(meta.name) · \(episodeTag(item))" + (item.episodeTitle.map { " · \($0)" } ?? "")
    }

    private func seasons(_ meta: MetaDetail) -> some View {
        let all = meta.seasons
        let current = all.indices.contains(season) ? all[season] : all[0]
        return VStack(alignment: .leading, spacing: 24) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 20) {
                    ForEach(Array(all.enumerated()), id: \.offset) { index, item in
                        Button(item.name) { season = index }
                            .buttonStyle(.bordered)
                            .tint(index == season ? .white : .gray)
                    }
                }
                .padding(.vertical, 12)
            }
            LazyVStack(alignment: .leading, spacing: 16) {
                ForEach(current.episodes, id: \.id) { episode in
                    NavigationLink(value: Route.sources(meta, videoId: episode.id, title: "\(meta.name) · S\(episode.season) E\(episode.episode) · \(episode.title)")) {
                        HStack(spacing: 24) {
                            RemoteImage(url: episode.thumbnail, placeholder: "E\(episode.episode)")
                                .frame(width: 280, height: 158)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                            VStack(alignment: .leading, spacing: 8) {
                                Text("\(episode.episode). \(episode.title)").font(.headline)
                                if let released = episode.released {
                                    Text(released).font(.caption).foregroundStyle(.secondary)
                                }
                                if let overview = episode.overview {
                                    Text(overview).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if episode.watched {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                            }
                        }
                        .padding(12)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func load() async {
        error = nil
        do {
            let loaded = try await store.kit.loadMeta(type: type, id: id)
            meta = loaded
            // Open on the season Continue Watching is in.
            if let progress = store.continueWatching.first(where: { $0.contentId == loaded.id }),
               let index = loaded.seasons.firstIndex(where: { $0.number == progress.season }) {
                season = index
            }
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
