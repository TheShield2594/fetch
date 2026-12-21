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
        case ambient, theme, appIcon, check, playback, layout, details, tmdb, homeRows, homeFolders, phone, filterRows, licenses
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
        ]),
        (.layout, "Layout", []),
        (.details, "Details", []),
        (.tmdb, "TMDB", []),
        (.homeRows, "Home rows", []),
        (.homeFolders, "Home folders", []),
        (.phone, "Configure from phone", ["Backup", "Restore", "Addons"]),
        (.filterRows, "Filter rows", []),
        (.licenses, "Open-source licenses", []),
    ]

    /// Pages that follow the Fetch website, hidden while this Apple TV isn't signed in to one.
    private static let syncedPages: Set<Page> = [.playback, .layout, .details, .tmdb, .homeRows, .homeFolders]

    private var entries: [SettingsSearchEntry] {
        Self.pages.filter { store.isPaired || !Self.syncedPages.contains($0.page) }.flatMap { item -> [SettingsSearchEntry] in
            let place = tr(item.title)
            var list = [SettingsSearchEntry(id: item.page.rawValue, title: place, englishTitle: item.title, place: place, keywords: [])]
            list += item.settings.map {
                SettingsSearchEntry(id: "\(item.page.rawValue)#\($0)", title: tr($0), englishTitle: $0, place: place, keywords: [])
            }
            // The website's settings on a synced page, in the words that page shows them in.
            if [.layout, .details, .tmdb].contains(item.page) {
                for section in store.kit.syncedSettings(page: syncedKey(item.page)) {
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

    private func syncedKey(_ page: Page) -> String {
        switch page {
        case .layout: return "home"
        case .details: return "details"
        default: return "tmdb"
        }
    }

    @ViewBuilder
    private func destination(_ id: String) -> some View {
        switch Page(rawValue: String(id.split(separator: "#").first ?? "")) {
        case .ambient: AmbientSettingsView()
        case .theme: ThemeView()
        case .appIcon: AppIconView()
        case .check: CheckEverythingView()
        case .playback: PlaybackSettingsView()
        case .layout: SyncedSettingsView(page: "home", title: "Layout")
        case .details: SyncedSettingsView(page: "details", title: "Details")
        case .tmdb: SyncedSettingsView(page: "tmdb", title: "TMDB")
        case .homeRows: HomeRowsView()
        case .homeFolders: CollectionsEditorView(store: store)
        case .phone: PhoneSetupView()
        case .filterRows: FilterRowsView()
        case .licenses, .none: LicensesView()
        }
    }
}
