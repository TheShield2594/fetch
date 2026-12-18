import FetchShared
import SwiftUI

/// The Live TV tab, as the Android TV's guide: the live channels of the profile's addons (their
/// `tv` catalogs) and of its Jellyfin and Emby servers, one source at a time, narrowed by the catalog's genres or to the profile's
/// favourites, with what's on now and next where the addon says. Selecting a channel lists its
/// sources; hold OK on one to make it a favourite. Playing a channel isn't watching a title: it
/// leaves no resume point and isn't scrobbled.
struct LiveTvView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var sources: [LiveTvSourceSummary] = []
    @State private var sourceKey = ""
    @State private var filter = LiveFilter.all
    @State private var channels: [LiveChannelSummary] = []
    @State private var widened = false
    @State private var favourites: Set<String> = []
    @State private var recordings: [LiveRecordingSummary] = []
    @State private var loading = false
    @State private var error: String?

    /// What the guide lists: every channel, the favourites, or one of the catalog's genres.
    enum LiveFilter: Hashable {
        case all
        case favourites
        case genre(String)
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 30) {
                    if sources.isEmpty {
                        Text("No live channels yet")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity)
                            .padding(60)
                    } else {
                        pickers
                        if widened, case .genre(let name) = filter {
                            Text(tr("Nothing in %@ right now, so every channel is shown.", name))
                                .foregroundStyle(.secondary)
                        }
                        channelList
                        if !recordings.isEmpty {
                            recordingsRow
                        }
                    }
                }
                .padding(.horizontal, 64)
                .padding(.vertical, 30)
            }
            .navigationTitle("Live TV")
            .fetchRoutes($path)
        }
        .task(id: "\(store.addonsVersion)-\(store.liveTvServersVersion)-\(store.currentSlot)") {
            start()
            // A server that fails just has no recordings here.
            recordings = (try? await store.kit.loadLiveTvRecordings()) ?? []
        }
        // An addon sync can change a source's channels while its key and filter stay the same.
        .task(id: "\(sourceKey)-\(filter)-\(store.addonsVersion)") { await load() }
    }

    /// The source (when there is more than one) and the filter.
    @ViewBuilder
    private var pickers: some View {
        HStack(spacing: 40) {
            if sources.count > 1 {
                Picker("Source", selection: Binding(get: { sourceKey }, set: pick(source:))) {
                    ForEach(sources, id: \.key) { source in
                        Text(verbatim: source.label).tag(source.key)
                    }
                }
                .pickerStyle(.menu)
            }
            Picker("Genre", selection: Binding(get: { filter }, set: pick(filter:))) {
                if source?.genreRequired != true {
                    Text("All").tag(LiveFilter.all)
                }
                Text("Favourites").tag(LiveFilter.favourites)
                ForEach(source?.genres ?? [], id: \.self) { name in
                    Text(verbatim: name).tag(LiveFilter.genre(name))
                }
            }
            .pickerStyle(.menu)
        }
    }

    @ViewBuilder
    private var channelList: some View {
        let shown = filter == .favourites ? channels.filter { favourites.contains($0.key) } : channels
        if loading && channels.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        } else if let error {
            VStack(spacing: 12) {
                Text("Couldn’t load the channels").font(.title3)
                MessageView(message: error) { Task { await load() } }
            }
            .frame(maxWidth: .infinity)
        } else if shown.isEmpty {
            Text(filter == .favourites ? tr("No favourites yet. Hold OK on a channel to add it.") : tr("This source has no channels right now."))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(60)
        } else {
            LazyVStack(alignment: .leading, spacing: 16) {
                ForEach(shown, id: \.key) { channel in
                    LiveChannelRow(channel: channel, favourite: favourites.contains(channel.key)) {
                        play(channel)
                    } toggleFavourite: {
                        toggle(channel)
                    }
                }
            }
        }
    }

    /// The servers' finished recordings, as the Android TV lists them under its guide.
    private var recordingsRow: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Recordings").font(.title3.bold())
            ScrollView(.horizontal) {
                LazyHStack(spacing: 40) {
                    ForEach(recordings, id: \.id) { recording in
                        Button {
                            guard let meta = store.kit.liveRecordingPage(id: recording.id) else { return }
                            path.append(Route.sources(meta, videoId: recording.id, title: recording.name))
                        } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                AsyncImage(url: recording.image.flatMap(URL.init(string:))) { image in
                                    image.resizable().scaledToFill()
                                } placeholder: {
                                    Image(systemName: "tv").font(.title).foregroundStyle(.secondary)
                                }
                                .frame(width: 400, height: 225)
                                .clipped()
                                Text(verbatim: recording.name).font(.headline).lineLimit(1)
                                Text(verbatim: recording.sourceLabel).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                            }
                            .frame(width: 400)
                        }
                        .buttonStyle(.card)
                    }
                }
                .padding(.vertical, 20)
            }
        }
    }

    private var source: LiveTvSourceSummary? { sources.first { $0.key == sourceKey } }

    private func start() {
        sources = store.kit.liveTvSources()
        favourites = Set(store.kit.liveTvFavourites())
        if source == nil {
            pick(source: sources.first?.key ?? "")
        }
    }

    /// A source opens on the genre last picked for it, as on the Android TV.
    private func pick(source key: String) {
        sourceKey = key
        let saved = store.kit.liveTvGenre(sourceKey: key)
        let option = sources.first { $0.key == key }
        if let saved, option?.genres.contains(saved) == true {
            filter = .genre(saved)
        } else if option?.genreRequired == true, let first = option?.genres.first {
            filter = .genre(first)
        } else {
            filter = .all
        }
    }

    private func pick(filter chosen: LiveFilter) {
        filter = chosen
        switch chosen {
        case .genre(let name): _ = store.kit.setLiveTvGenre(sourceKey: sourceKey, genre: name)
        case .all: _ = store.kit.setLiveTvGenre(sourceKey: sourceKey, genre: nil)
        case .favourites: break
        }
    }

    private func load() async {
        guard !sourceKey.isEmpty else {
            channels = []
            return
        }
        let key = sourceKey
        let chosen = filter
        var genre: String?
        if case .genre(let name) = chosen { genre = name }
        loading = true
        error = nil
        defer { loading = false }
        do {
            // Favourites are looked for in every genre a source needs, not only its first.
            let list: LiveChannelList
            if chosen == .favourites {
                list = try await store.kit.loadLiveTvFavourites(sourceKey: key)
            } else {
                list = try await store.kit.loadLiveTvChannels(sourceKey: key, genre: genre)
            }
            guard key == sourceKey else { return }
            channels = list.channels
            widened = list.genreWidened
        } catch is CancellationError {
            return
        } catch {
            channels = []
            self.error = error.localizedDescription
        }
    }

    private func play(_ channel: LiveChannelSummary) {
        guard let meta = store.kit.liveChannelPage(channelKey: channel.key) else { return }
        // What the player steps through with left and right, as the Android TV's lineup.
        store.liveLineup = channels
        path.append(Route.sources(meta, videoId: channel.videoId, title: channel.name))
    }

    private func toggle(_ channel: LiveChannelSummary) {
        if store.kit.toggleLiveTvFavourite(channelKey: channel.key) {
            favourites = Set(store.kit.liveTvFavourites())
        }
    }
}

/// One channel: its logo and name, what's on now with its times, and what's next.
private struct LiveChannelRow: View {
    let channel: LiveChannelSummary
    let favourite: Bool
    let play: () -> Void
    let toggleFavourite: () -> Void
    @EnvironmentObject private var store: AddonStore
    @State private var programmes: [LiveProgrammeSummary] = []
    /// The time now and next are worked out for, moved on each minute even when a read fails.
    @State private var clockNow = Date()

    var body: some View {
        Button(action: play) {
            HStack(spacing: 30) {
                AsyncImage(url: channel.logo.flatMap(URL.init(string:))) { image in
                    image.resizable().scaledToFit()
                } placeholder: {
                    Image(systemName: "tv").font(.title2).foregroundStyle(.secondary)
                }
                .frame(width: 120, height: 80)
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 12) {
                        Text(verbatim: channel.name).font(.headline)
                        if favourite {
                            Image(systemName: "star.fill").foregroundStyle(.yellow).font(.caption)
                        }
                    }
                    let onAir = nowAndNext
                    if let now = onAir.0 {
                        HStack(spacing: 10) {
                            Text("Live now").bold()
                            Text(verbatim: "\(now.title) · \(times(now))")
                        }
                        .font(.callout)
                        .lineLimit(1)
                    }
                    if let next = onAir.1 {
                        Text(tr("Next: %@", "\(next.title) · \(times(next))"))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                Spacer()
            }
        }
        .buttonStyle(.card)
        .contextMenu {
            Button(action: toggleFavourite) {
                Label("Favourite", systemImage: "star.fill")
            }
        }
        // Read again every minute while the row shows, so now and next move on with the clock;
        // the kit keeps a channel's guide for half an hour, so this rarely asks the addon.
        .task(id: channel.key) {
            while !Task.isCancelled {
                if let loaded = try? await store.kit.loadLiveTvProgrammes(channelKey: channel.key) {
                    programmes = loaded
                }
                clockNow = Date()
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        }
    }

    private var nowAndNext: (LiveProgrammeSummary?, LiveProgrammeSummary?) {
        let nowMs = Int64(clockNow.timeIntervalSince1970 * 1000)
        let current = programmes.first { $0.startMs <= nowMs && nowMs < $0.endMs }
        let next = programmes.first { $0.startMs >= (current?.endMs ?? nowMs) }
        return (current, next)
    }

    private func times(_ programme: LiveProgrammeSummary) -> String {
        tr("%@–%@", Self.clock.string(from: date(programme.startMs)), Self.clock.string(from: date(programme.endMs)))
    }

    private func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

    private static let clock: DateFormatter = {
        let formatter = DateFormatter()
        formatter.timeStyle = .short
        formatter.dateStyle = .none
        return formatter
    }()
}
