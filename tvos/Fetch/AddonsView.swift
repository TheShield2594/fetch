import FetchShared
import SwiftUI

/// The installed addons: their catalogs, their order, removing them, and installing another.
struct AddonsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var link = ""
    @State private var installing = false
    @AppStorage(SourcePlayerChoice.key) private var sourcePlayer = SourcePlayerChoice.ask.rawValue

    var body: some View {
        NavigationStack(path: $path) {
            List {
                Section {
                    header
                }
                switch store.phase {
                case .loading:
                    ProgressView("Loading your addons…")
                case .ready where store.addons.isEmpty:
                    Text("No addons installed. Add one below.")
                        .foregroundStyle(.secondary)
                case .ready:
                    ForEach(Array(store.addons.enumerated()), id: \.element.id) { index, addon in
                        Section(addon.name) {
                            if addon.catalogs.isEmpty {
                                Text("No catalogs").foregroundStyle(.secondary)
                            }
                            ForEach(addon.catalogs, id: \.self) { catalog in
                                NavigationLink(value: Route.catalog(catalog)) {
                                    Label(catalog.name, systemImage: catalog.type == "series" ? "tv" : "film")
                                }
                            }
                            HStack(spacing: 30) {
                                Button("Move up") { store.move(addon, by: -1) }
                                    .disabled(index == 0)
                                Button("Move down") { store.move(addon, by: 1) }
                                    .disabled(index == store.addons.count - 1)
                                Button("Remove", role: .destructive) { store.remove(addon) }
                            }
                        }
                    }
                }
                Section {
                    Picker("Play sources in", selection: $sourcePlayer) {
                        ForEach(SourcePlayerChoice.all, id: \.rawValue) { choice in
                            Text(choice.label).tag(choice.rawValue)
                        }
                    }
                } header: {
                    Text("Playback")
                } footer: {
                    Text(playbackFooter)
                }
                Section("Add an addon") {
                    TextField("https:// or stremio:// link", text: $link)
                        .textContentType(.URL)
                        .autocorrectionDisabled()
                    Button(installing ? "Installing…" : "Install") {
                        installing = true
                        Task {
                            await store.install(link)
                            if store.installError == nil { link = "" }
                            installing = false
                        }
                    }
                    .disabled(installing || link.isEmpty)
                    if let error = store.installError {
                        Text(error).foregroundStyle(.red)
                    }
                }
            }
            .fetchRoutes()
        }
    }

    private var header: some View {
        HStack(spacing: 24) {
            Image("Mark")
                .resizable()
                .frame(width: 80, height: 80)
            VStack(alignment: .leading) {
                Text("Fetch").font(.title2.bold())
                Text(versionLine).font(.caption).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 8)
    }

    private var playbackFooter: String {
        let installed = ExternalPlayer.installed.map(\.name)
        let found = installed.isEmpty ? "Neither Infuse nor VLC is installed." : "Installed: \(installed.joined(separator: ", "))."
        return "Fetch's player opens MP4 and HLS sources; Infuse and VLC also open MKV. Progress in another player isn't saved to Continue Watching. " + found
    }

    private var versionLine: String {
        let name = Bundle.main.object(forInfoDictionaryKey: "FetchVersionName") as? String
        return "Version \(name ?? "?") · Apple TV preview"
    }
}
