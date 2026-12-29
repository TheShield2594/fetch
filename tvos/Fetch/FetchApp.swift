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
                    TabView(selection: $store.tab) {
                        HomeView()
                            .tabItem { Label("Home", systemImage: "house") }
                            .tag(AppTab.home)
                        SearchView()
                            .tabItem { Label("Search", systemImage: "magnifyingglass") }
                            .tag(AppTab.search)
                        // Either can be left out in Settings › Layout, as from the Android TV's sidebar.
                        if store.layout.discoverTab {
                            DiscoverView()
                                .tabItem { Label("Discover", systemImage: "sparkles") }
                                .tag(AppTab.discover)
                        }
                        if store.layout.libraryTab {
                            LibraryView()
                                .tabItem { Label("Library", systemImage: "books.vertical") }
                                .tag(AppTab.library)
                        }
                        // A shelf for each picked library of the profile's media servers, while
                        // one is enabled, as the Android TV's sidebar has Servers.
                        if store.showsServers {
                            ServersView()
                                .tabItem { Label("Servers", systemImage: "server.rack") }
                                .tag(AppTab.servers)
                        }
                        // YouTube while the profile is signed in to it (Settings › YouTube), and YouTube
                        // Kids instead on a kids profile whose parent turned it on, as on the Android TV.
                        if store.kit.youTubeTabShown() {
                            YouTubeView()
                                .tabItem { Label { Text(verbatim: "YouTube") } icon: { Image(systemName: "play.rectangle") } }
                                .tag(AppTab.youtube)
                        }
                        if store.kit.youTubeKidsShown() {
                            YouTubeKidsView()
                                .tabItem { Label { Text(verbatim: "YouTube Kids") } icon: { Image(systemName: "play.rectangle") } }
                                .tag(AppTab.youtubeKids)
                        }
                        if store.showsLiveTv {
                            LiveTvView()
                                .tabItem { Label("Live TV", systemImage: "tv") }
                                .tag(AppTab.liveTv)
                        }
                        CalendarView()
                            .tabItem { Label("Calendar", systemImage: "calendar") }
                            .tag(AppTab.calendar)
                        AddonsView()
                            .tabItem { Label("Addons", systemImage: "puzzlepiece.extension") }
                            .tag(AppTab.addons)
                        SettingsView()
                            .tabItem { Label("Settings", systemImage: "gear") }
                            .tag(AppTab.settings)
                    }
                    // Servers goes with the last enabled server: Home takes its place, as on the Android TV.
                    .onChange(of: store.showsServers) { _, shows in
                        if !shows && store.tab == .servers { store.tab = .home }
                    }
                    // So do Discover and the Library, turned off here or on another device.
                    .onChange(of: store.layout.discoverTab) { _, shows in
                        if !shows && store.tab == .discover { store.tab = .home }
                    }
                    .onChange(of: store.layout.libraryTab) { _, shows in
                        if !shows && store.tab == .library { store.tab = .home }
                    }
                    .modifier(SimpleProfileText(isSimple: store.isSimple))
                    // The profile's theme (Settings › Theme): its accent and its ground.
                    .modifier(ProfileTheme(look: store.theme))
                    // While someone helps from the Fetch website, a line says so on every tab.
                    .overlay(alignment: .top) { HelperBanner() }
                    // "It has started", for a programme with a reminder.
                    .modifier(LiveReminderHost())
                    // The profile's Ambient Mode, over every tab once the remote sits idle.
                    .overlay { AmbientModeHost() }
                }
            }
            // The profile's "Poster labels" (synced): titles and years under posters everywhere.
            .environment(\.posterLabels, store.layout.posterLabels)
            // Its card width and corners.
            .environment(\.cardMetrics, CardMetrics(store.layout))
            .environmentObject(store)
            .task { await store.start() }
            // A Top Shelf item: its title, on Home.
            .onOpenURL { url in
                guard let route = TopShelfFeed.route(for: url) else { return }
                store.tab = .home
                store.openRequest = route
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { Task { await store.resumed() } }
            }
        }
    }
}

/// A Simple profile reads bigger, as on the Android TV (its `SIMPLE_PROFILE_FONT_SCALE`, 1.2):
/// two Dynamic Type sizes up, about a fifth larger, or the system's own size where that is larger
/// still. Anyone else keeps the system's own size.
struct SimpleProfileText: ViewModifier {
    let isSimple: Bool

    func body(content: Content) -> some View {
        if isSimple {
            content.dynamicTypeSize(.xxLarge...)
        } else {
            content
        }
    }
}

/// The app's tabs, for [AddonStore.tab].
enum AppTab: Hashable {
    case home, search, discover, library, servers, youtube, youtubeKids, liveTv, calendar, addons, settings
}

/// Where a screen can lead; each tab's NavigationStack resolves these.
enum Route: Hashable {
    case catalog(CatalogSummary)
    case detail(type: String, id: String, name: String)
    /// A title's page, which starts it as its Play button would (Play on the card that ends a movie).
    case play(type: String, id: String, name: String)
    /// A title's page, which starts [videoId] (an episode from the queue) as soon as it's read.
    case playVideo(type: String, id: String, name: String, videoId: String)
    /// As [playVideo], from the beginning rather than where it was stopped ("Start from beginning").
    case playFromStart(type: String, id: String, name: String, videoId: String)
    /// As [playVideo], to the sources list rather than Play's own pick ("Play manually").
    case playVideoManually(type: String, id: String, name: String, videoId: String)
    /// A studio's or network's titles on TMDB ([kind] "company" or "network").
    case company(kind: String, id: Int, name: String)
    case sources(MetaDetail, videoId: String, title: String)
    /// A live channel's sources to pick from ("Play manually"), which it otherwise never shows.
    case channelSources(MetaDetail, videoId: String, title: String)
    /// A cast page: TMDB's id for the person (0 when the addon gave only the name).
    case person(id: Int, name: String)
    /// A collection's folder.
    case folder(FolderSummary)
    /// The profile's watch statistics, from the Fetch website.
    case stats
    /// How each addon answers: response times and failures.
    case addonHealth
}

extension View {
    /// The destinations every tab shares, and [openRoute] for screens over the tab (the player)
    /// to open one in it.
    func fetchRoutes(_ path: Binding<NavigationPath>) -> some View {
        let opener = OpenRoute { path.wrappedValue.append($0) }
        let closer = CloseRoutes { path.wrappedValue = NavigationPath() }
        return navigationDestination(for: Route.self) { route in
            RouteView(route: route).environment(\.openRoute, opener).environment(\.closeRoutes, closer)
        }
        .environment(\.openRoute, opener)
        .environment(\.closeRoutes, closer)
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
        case .playFromStart(let type, let id, let name, let videoId):
            DetailView(type: type, id: id, name: name, playOnLoad: true, playVideoId: videoId, fromStart: true)
        case .playVideoManually(let type, let id, let name, let videoId):
            DetailView(type: type, id: id, name: name, playOnLoad: true, playVideoId: videoId, manual: true)
        case .company(let kind, let id, let name):
            CompanyView(kind: kind, id: id, name: name)
        case .sources(let meta, let videoId, let title):
            SourcesView(meta: meta, videoId: videoId, title: title)
        case .channelSources(let meta, let videoId, let title):
            SourcesView(meta: meta, videoId: videoId, title: title, manual: true)
        case .person(let id, let name):
            PersonView(tmdbId: id, name: name)
        case .folder(let folder):
            FolderView(folder: folder)
        case .stats:
            StatsView()
        case .addonHealth:
            AddonHealthView()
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

/// Closes everything open in the tab's stack, back to the tab's own screen.
struct CloseRoutes {
    let close: () -> Void

    func callAsFunction() { close() }
}

private struct CloseRoutesKey: EnvironmentKey {
    static let defaultValue: CloseRoutes? = nil
}

extension EnvironmentValues {
    var openRoute: OpenRoute? {
        get { self[OpenRouteKey.self] }
        set { self[OpenRouteKey.self] = newValue }
    }

    var closeRoutes: CloseRoutes? {
        get { self[CloseRoutesKey.self] }
        set { self[CloseRoutesKey.self] = newValue }
    }
}
