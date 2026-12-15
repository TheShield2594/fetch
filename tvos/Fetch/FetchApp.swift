import FetchShared
import SwiftUI

/// The Apple TV app (plans/026-apple-tv-build.md): Home, Search and Addons, over the same Kotlin
/// code as the Android TV and desktop apps.
@main
struct FetchApp: App {
    @StateObject private var store = AddonStore()

    var body: some Scene {
        WindowGroup {
            TabView {
                HomeView()
                    .tabItem { Label("Home", systemImage: "house") }
                SearchView()
                    .tabItem { Label("Search", systemImage: "magnifyingglass") }
                AddonsView()
                    .tabItem { Label("Addons", systemImage: "puzzlepiece.extension") }
            }
            .environmentObject(store)
            .task { await store.load() }
        }
    }
}

/// Where a screen can lead; each tab's NavigationStack resolves these.
enum Route: Hashable {
    case catalog(CatalogSummary)
    case detail(type: String, id: String, name: String)
    case sources(MetaDetail, videoId: String, title: String)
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
            }
        }
    }
}
