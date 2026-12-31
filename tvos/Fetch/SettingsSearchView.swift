import FetchShared
import SwiftUI

/// Settings › Search (#1644): find a setting by name, then open the page that has it. The rows
/// are this app's own pages and the settings on them, the synced ones as the website has them;
/// the kit ranks them with the matcher the Android TV and desktop use, so an English word finds a
/// setting in any language.
struct SettingsSearchView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var query = ""

    /// A page Search can open.
    private enum Page: String {
        case ambient, theme, appIcon, check, playback, skipMarkers, layout, details, tmdb, mdbListRatings, animeSkip, tracking
        case homeRows, homeFolders, phone, filterRows, licenses, website, profile, hiddenTitles, mediaServers, liveTv
        case trakt, simkl, mdbList, aniList, mal, advanced, importHistory
        case playerInterface, subtitles, streams, ranking, badgePacks
    }

    /// Each page with its English title, and the English settings on it.
    private static let pages: [(page: Page, title: String, settings: [String])] = [
        (.ambient, "Ambient Mode", ["Start After", "Show", "Artwork", "Clock", "Catalogs"]),
        (.theme, "Theme", ["Custom", "Fetch", "White", "Ocean", "Emerald", "Amber"]),
        (.appIcon, "App icon", ["Original", "Arctic blue", "Emerald", "Copper", "Graphite"]),
        (.check, "Check everything", ["Sources", "Website sync", "Media servers", "Trackers", "Storage", "TV clock", "Get help", "Copy diagnostics to your phone"]),
        (.playback, "Playback", [
            "Skip intro", "Intro / Opening", "Recap", "Outro / Ending", "End Credits", "Auto-play next episode", "Countdown",
            "Are You Still Watching?", "Episode Threshold", "Next episode threshold mode", "Threshold percentage", "Threshold minutes",
            "Post-play recommendations", "Movie recommendation timing", "Show the pick on the Play button", "Check what’s ready in the background",
            "Auto stream selection", "Best match", "Auto-play first source", "Auto-play regex match", "Regex pattern", "Allowed addons",
            "Stream selection timeout", "Start without waiting for every addon", "Skip back", "Skip forward",
            "Hide controls after", "Keep the seek time up for", "Audio", "Preferred audio language", "Secondary audio language",
            "Night mode", "Number of channels", "Auto Sync Subtitles", "Auto Sync Tolerance", "Thorough Auto Sync Search",
        ]),
        (.playerInterface, "Player interface", []),
        (.subtitles, "Subtitles", []),
        (.streams, "Streams", []),
        (.ranking, "Stream ranking", [
            "Preferred quality", "Preferred video codec", "Prefer HDR", "Preferred file size", "Preferred audio languages", "Preferred audio formats",
            "Preferred release groups", "Preferred keywords", "Preferred addons", "Prefer cached debrid results", "Prefer my own library",
            "Never auto-play CAM or telesync", "Skip Dolby Vision", "Skip HDR", "Skip 3D", "Skip audio languages", "Skip release types",
            "Skip audio formats", "Skip release groups", "Skip keywords", "Maximum quality", "Maximum file size", "Minimum file size",
            "Only these audio languages", "Results to keep", "Results per resolution",
        ]),
        (.badgePacks, "Badge packs", ["Badge pack address"]),
        (.skipMarkers, "Skip markers", ["IntroDB"]),
        (.layout, "Layout", ["Hidden from Up Next"]),
        (.details, "Details", []),
        (.tmdb, "TMDB", ["TMDB API key"]),
        (.mdbListRatings, "MDBList ratings", ["API key"]),
        (.animeSkip, "Anime Skip", ["Client ID"]),
        (.tracking, "Tracking", []),
        (.website, "Fetch website", ["Sign in to your Fetch website", "Sync now", "Sign out"]),
        (.profile, "Profile", ["Switch profile", "Manage profiles", "Add profile", "Parental limits", "Set PIN", "Copy settings", "Viewing activity", "Always allowed titles"]),
        (.hiddenTitles, "Hidden titles", ["Hide watched titles"]),
        (.mediaServers, "Media servers", ["Add Jellyfin server", "Add Emby server", "Connect Plex", "Media server quality"]),
        (.liveTv, "Live TV", []),
        (.trakt, "Trakt", []),
        (.simkl, "Simkl", []),
        (.mdbList, "MDBList", []),
        (.aniList, "AniList", []),
        (.mal, "MyAnimeList", []),
        (.homeRows, "Home rows", []),
        (.homeFolders, "Home folders", []),
        (.phone, "Configure from phone", ["Backup", "Restore", "Addons"]),
        (.filterRows, "Filter rows", []),
        (.licenses, "Open-source licenses", []),
        (.importHistory, "Import", ["Trakt", "Simkl", "MDBList", "AniList", "MyAnimeList"]),
        (.advanced, "Advanced", ["Experience mode", "Addon timeout", "Don’t wait for slow addons", "Clear Continue Watching cache"]),
    ]

    /// Pages that follow the Fetch website, hidden while this Apple TV isn't signed in to one.
    private static let syncedPages: Set<Page> = [.tracking, .homeRows, .homeFolders]

    /// Pages with a setting from the kit's synced pages, by the kit's page name.
    private static let kitPages: [Page: String] = [
        .layout: "home", .details: "details", .tmdb: "tmdb", .mdbListRatings: "mdblist", .animeSkip: "animeskip", .tracking: "tracking",
        .playerInterface: "player", .subtitles: "subtitles", .streams: "streams",
    ]

    /// Pages Essential mode leaves out of Settings (docs/essential-mode.md).
    private static let advancedPages: Set<Page> = [
        .playerInterface, .streams, .ranking, .badgePacks, .skipMarkers, .details, .animeSkip, .tracking, .homeRows, .homeFolders, .filterRows,
    ]

    /// The settings on a page Essential shows only in part.
    private static let essentialSettings: [Page: [String]] = [
        .playback: ["Stream selection", "Auto-play next episode", "Post-play recommendations", "Audio language"],
        .layout: [], .ambient: [], .advanced: ["Experience mode"],
    ]

    /// Whether [page] is on Settings for this profile and Apple TV now.
    private func offered(_ page: Page) -> Bool {
        switch page {
        case _ where store.isEssential && Self.advancedPages.contains(page): return false
        case _ where Self.syncedPages.contains(page): return store.isPaired
        // Playback holds the skip markers while paired; unpaired they're on Settings itself.
        case .liveTv: return store.kit.liveTvAllowed()
        case .profile: return store.profiles.count > 1 || store.isPaired
        default: return true
        }
    }

    private var entries: [SettingsSearchEntry] {
        Self.pages.filter { offered($0.page) }.flatMap { item -> [SettingsSearchEntry] in
            let place = tr(item.title)
            var list = [SettingsSearchEntry(id: item.page.rawValue, title: place, englishTitle: item.title, place: place, keywords: [])]
            let settings = store.isEssential ? Self.essentialSettings[item.page] ?? item.settings : item.settings
            list += settings.map {
                SettingsSearchEntry(id: "\(item.page.rawValue)#\($0)", title: tr($0), englishTitle: $0, place: place, keywords: [])
            }
            // The website's settings on a synced page, in the words that page shows them in.
            if let kitPage = Self.kitPages[item.page] {
                for section in store.kit.syncedSettings(page: kitPage) {
                    list += section.rows.map {
                        SettingsSearchEntry(
                            id: "\(item.page.rawValue)#\($0.feature).\($0.key)",
                            title: tr($0.title),
                            englishTitle: $0.title,
                            place: place,
                            keywords: [tr(section.title), section.title]
                        )
                    }
                }
            }
            return list
        }
    }

    private var results: [SettingsSearchEntry] { store.kit.searchSettings(query: query, entries: entries) }

    var body: some View {
        List {
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                Text("Type part of a setting’s name.").foregroundStyle(.secondary)
            } else if results.isEmpty {
                Text(tr("No settings match \"%@\".", query)).foregroundStyle(.secondary)
            } else {
                ForEach(results, id: \.id) { entry in
                    NavigationLink {
                        destination(entry.id)
                    } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(entry.title)
                            if entry.title != entry.place {
                                Text(entry.place).font(.callout).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
        }
        .searchable(text: $query, prompt: Text("Search settings"))
        .navigationTitle("Search")
    }

    @ViewBuilder
    private func destination(_ id: String) -> some View {
        switch Page(rawValue: String(id.split(separator: "#").first ?? "")) {
        case .ambient: AmbientSettingsView()
        case .theme: ThemeView()
        case .appIcon: AppIconView()
        case .check: CheckEverythingView()
        case .playback: PlaybackSettingsView()
        case .playerInterface: SyncedSettingsView(page: "player", title: "Player interface")
        case .subtitles: SyncedSettingsView(page: "subtitles", title: "Subtitles")
        case .streams: SyncedSettingsView(page: "streams", title: "Streams")
        case .ranking: RankingRulesView()
        case .badgePacks: BadgePacksView()
        case .skipMarkers: SkipMarkerSettingsView()
        case .advanced: AdvancedSettingsView()
        case .importHistory: ImportView()
        case .layout: SyncedSettingsView(page: "home", title: "Layout")
        case .details: SyncedSettingsView(page: "details", title: "Details")
        case .tmdb: SyncedSettingsView(page: "tmdb", title: "TMDB")
        case .mdbListRatings: SyncedSettingsView(page: "mdblist", title: "MDBList ratings")
        case .animeSkip: SyncedSettingsView(page: "animeskip", title: "Anime Skip")
        case .tracking: SyncedSettingsView(page: "tracking", title: "Tracking")
        case .website: SettingsSectionPage(title: "Fetch website") { WebsiteSection() }
        case .profile: SettingsSectionPage(title: "Profile") { ProfileSettingsSection() }
        case .hiddenTitles: SettingsSectionPage(title: "Hidden titles") { HiddenTitlesSection() }
        case .mediaServers: SettingsSectionPage(title: "Media servers") { MediaServersSection() }
        case .liveTv: SettingsSectionPage(title: "Live TV") { LiveTvSettingsSection() }
        case .trakt: SettingsSectionPage(title: "Trakt") { TrackerSection(tracker: .trakt) }
        case .simkl: SettingsSectionPage(title: "Simkl") { TrackerSection(tracker: .simkl) }
        case .mdbList: SettingsSectionPage(title: "MDBList") { TrackerSection(tracker: .mdblist) }
        case .aniList: SettingsSectionPage(title: "AniList") { TrackerSection(tracker: .anilist) }
        case .mal: SettingsSectionPage(title: "MyAnimeList") { TrackerSection(tracker: .mal) }
        case .homeRows: HomeRowsView()
        case .homeFolders: CollectionsEditorView(store: store)
        case .phone: PhoneSetupView()
        case .filterRows: FilterRowsView()
        case .licenses, .none: LicensesView()
        }
    }
}

/// One of Settings' sections on a page of its own, for a search result that opens it.
private struct SettingsSectionPage<Content: View>: View {
    let title: LocalizedStringKey
    @ViewBuilder let content: () -> Content

    var body: some View {
        List { content() }
            .navigationTitle(title)
    }
}
