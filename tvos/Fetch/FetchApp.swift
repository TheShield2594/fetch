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
    case sources(MetaDetail, videoId: String, title: String)
    /// A cast page: TMDB's id for the person (0 when the addon gave only the name).
    case person(id: Int, name: String)
    /// A collection's folder.
    case folder(FolderSummary)
    /// The profile's watch statistics, from the Fetch website.
    case stats
}

extension View {
    /// The destinations every tab shares.
    func fetchRoutes() -> some View {
        navigationDestination(for: Route.self) { route in
            switch route {
            case .catalog(let catalog):
                CatalogView(catalog: catalog)
            case .detail(let type, let id, let name):
                DetailView(type: type, id: id, name: name)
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
}
