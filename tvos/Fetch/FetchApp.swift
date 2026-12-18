import FetchShared
import SwiftUI

/// The Apple TV app (plans/026-apple-tv-build.md): Home, Search and Addons, over the same Kotlin
/// code as the Android TV and desktop apps.
@main
struct FetchApp: App {
    @StateObject private var store = AddonStore()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            Group {
                switch store.phase {
                case .welcome:
                    WelcomeView()
                case .choosingProfile:
                    ProfilePickerView()
                case .loading where store.addons.isEmpty:
                    ProgressView("Loading…")
                case .loading, .ready:
                    TabView {
                        HomeView()
                            .tabItem { Label("Home", systemImage: "house") }
                        SearchView()
                            .tabItem { Label("Search", systemImage: "magnifyingglass") }
                        DiscoverView()
                            .tabItem { Label("Discover", systemImage: "sparkles") }
                        LibraryView()
                            .tabItem { Label("Library", systemImage: "books.vertical") }
                        if store.showsLiveTv {
                            LiveTvView()
                                .tabItem { Label("Live TV", systemImage: "tv") }
                        }
                        CalendarView()
                            .tabItem { Label("Calendar", systemImage: "calendar") }
                        AddonsView()
                            .tabItem { Label("Addons", systemImage: "puzzlepiece.extension") }
                        SettingsView()
                            .tabItem { Label("Settings", systemImage: "gear") }
                    }
                }
            }
            .environmentObject(store)
            .task { await store.start() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await store.resumed() } }
            }
        }
    }
}

/// Where a screen can lead; each tab's NavigationStack resolves these.
enum Route: Hashable {
    case catalog(CatalogSummary)
    case detail(type: String, id: String, name: String)
    /// A title's page, which starts it as its Play button would (Play on the card that ends a movie).
    case play(type: String, id: String, name: String)
    /// A title's page, which starts [videoId] (an episode from the queue) as soon as it's read.
    case playVideo(type: String, id: String, name: String, videoId: String)
    case sources(MetaDetail, videoId: String, title: String)
    /// A cast page: TMDB's id for the person (0 when the addon gave only the name).
    case person(id: Int, name: String)
    /// A collection's folder.
    case folder(FolderSummary)
    /// The profile's watch statistics, from the Fetch website.
    case stats
}

extension View {
    /// The destinations every tab shares, and [openRoute] for screens over the tab (the player)
    /// to open one in it.
    func fetchRoutes(_ path: Binding<NavigationPath>) -> some View {
        let opener = OpenRoute { path.wrappedValue.append($0) }
        return navigationDestination(for: Route.self) { route in
            RouteView(route: route).environment(\.openRoute, opener)
        }
        .environment(\.openRoute, opener)
    }
}

/// A [Route]'s screen.
private struct RouteView: View {
    let route: Route

    var body: some View {
        switch route {
        case .catalog(let catalog):
            CatalogView(catalog: catalog)
        case .detail(let type, let id, let name):
            DetailView(type: type, id: id, name: name)
        case .play(let type, let id, let name):
            DetailView(type: type, id: id, name: name, playOnLoad: true)
        case .playVideo(let type, let id, let name, let videoId):
            DetailView(type: type, id: id, name: name, playOnLoad: true, playVideoId: videoId)
        case .sources(let meta, let videoId, let title):
            SourcesView(meta: meta, videoId: videoId, title: title)
        case .person(let id, let name):
            PersonView(tmdbId: id, name: name)
        case .folder(let folder):
            FolderView(folder: folder)
        case .stats:
            StatsView()
        }
    }
}

/// Opens a [Route] in the tab's stack, from a screen covering it.
struct OpenRoute {
    let open: (Route) -> Void

    func callAsFunction(_ route: Route) { open(route) }
}

private struct OpenRouteKey: EnvironmentKey {
    static let defaultValue: OpenRoute? = nil
}

extension EnvironmentValues {
    var openRoute: OpenRoute? {
        get { self[OpenRouteKey.self] }
        set { self[OpenRouteKey.self] = newValue }
    }
}
