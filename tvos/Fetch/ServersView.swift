import SwiftUI
import FetchShared

/// The Servers tab, as the Android TV's Servers page: a shelf for each library picked in the open
/// profile's enabled Jellyfin, Emby and Plex servers, its newest titles with View all, or what
/// went wrong with Retry, Sign in again or Open server settings. The tab shows while a server is
/// enabled, as the Android TV's sidebar entry does.
struct ServersView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var shelves: [ServerShelfSummary]?
    @State private var error: String?

    private var reloadKey: String {
        "\(store.mediaServersVersion)-\(store.currentSlot)-\(store.addonsVersion)"
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 40) {
                    content
                }
                .padding(.horizontal, 60)
                .padding(.vertical, 40)
            }
            .navigationTitle("Servers")
            .fetchRoutes($path)
        }
        .task(id: reloadKey) { await load() }
    }

    @ViewBuilder
    private var content: some View {
        if let shelves {
            if shelves.isEmpty {
                VStack(spacing: 24) {
                    Text("No libraries selected").font(.title3)
                    chooseLibraries
                }
                .frame(maxWidth: .infinity)
                .padding(60)
            } else {
                ForEach(shelves, id: \.key) { shelf in
                    shelfView(shelf)
                }
            }
        } else if let error {
            MessageView(message: error) { Task { await load() } }
        } else {
            ProgressView("Loading…").frame(maxWidth: .infinity).padding(60)
        }
    }

    @ViewBuilder
    private func shelfView(_ shelf: ServerShelfSummary) -> some View {
        if let failure = shelf.failure {
            VStack(alignment: .leading, spacing: 20) {
                Text(tr("Couldn’t load %@", shelf.title)).font(.headline)
                switch failure {
                case ServerShelfActions.shared.SIGN_IN:
                    NavigationLink("Sign in again") { MediaServerDetailView(serverId: shelf.serverId) }
                case ServerShelfActions.shared.SETTINGS:
                    NavigationLink("Open server settings") { MediaServerDetailView(serverId: shelf.serverId) }
                default:
                    Button("Retry") { Task { await load() } }
                }
            }
        } else if !shelf.items.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                PosterRow(title: shelf.title, items: shelf.items) { meta in
                    PosterCard(name: meta.name, poster: meta.poster, fallback: meta.posterFallback, caption: meta.releaseInfo) {
                        path.append(Route.detail(type: meta.type, id: meta.id, name: meta.name))
                    }
                    .contextMenu {
                        // TODO(parity): poster menu
                        Button("Not interested") { store.notInterested(meta) }
                    }
                }
                if shelf.hasMore {
                    NavigationLink(value: Route.catalog(shelf.catalog)) { Text("View all") }
                }
            }
        }
    }

    /// Settings › Media servers, or the one server's page when there is only one.
    @ViewBuilder
    private var chooseLibraries: some View {
        let enabled = store.mediaServers.filter { $0.enabled }
        if enabled.count == 1, let server = enabled.first {
            NavigationLink("Choose libraries") { MediaServerDetailView(serverId: server.id) }
        } else {
            NavigationLink("Choose libraries") { List { MediaServersSection() } }
        }
    }

    private func load() async {
        error = nil
        do {
            let loaded = try await store.kit.loadMediaServerShelves()
            guard !Task.isCancelled else { return }
            shelves = loaded
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
            self.error = error.localizedDescription
        }
    }
}

extension AddonStore {
    /// Whether the Servers tab shows: while one of the open profile's media servers is enabled.
    var showsServers: Bool {
        mediaServers.contains { $0.enabled }
    }
}
