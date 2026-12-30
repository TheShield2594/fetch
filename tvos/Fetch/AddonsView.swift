import FetchShared
import SwiftUI

/// The installed addons: their catalogs, their order, removing them, and installing another.
struct AddonsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var link = ""
    @State private var installing = false
    @State private var askingPin: PinRequest?
    @State private var configuring: ConfigureRequest?
    @AppStorage(SourcePlayerChoice.key) private var sourcePlayer = SourcePlayerChoice.ask.rawValue
    @AppStorage(MPVHDROutput.key) private var mpvHDROutput = false

    var body: some View {
        // A kids profile, or one with an age limit, manages addons with the parent PIN, as on the Android TV.
        ParentGated(tab: .addons) { addonsList }
    }

    private var addonsList: some View {
        NavigationStack(path: $path) {
            List {
                Section {
                    header
                }
                if let owner = store.addonsPinProfile, store.phase == .ready {
                    // A profile that reads the main profile's addons, which are locked: the list
                    // kept here shows until the main profile's PIN is entered for it.
                    Section {
                        Text(tr("These are %@'s addons. They sync with the Fetch website after that profile's PIN is entered.", owner.name))
                            .foregroundStyle(.secondary)
                        Button(tr("Enter %@'s PIN", owner.name)) {
                            askingPin = PinRequest(profile: owner)
                        }
                    }
                }
                switch store.phase {
                case .loading:
                    ProgressView("Loading your addons…")
                case .ready where store.addons.isEmpty:
                    Text("No addons installed. Add one below.")
                        .foregroundStyle(.secondary)
                case .ready:
                    ForEach(Array(store.addons.enumerated()), id: \.element.id) { index, addon in
                        addonSection(addon, index: index)
                    }
                case .welcome, .choosingProfile:
                    EmptyView()
                }
                if store.phase == .ready && !store.disabledAddons.isEmpty {
                    Section("Disabled") {
                        ForEach(store.disabledAddons, id: \.manifestUrl) { (addon: DisabledAddonSummary) in
                            Button {
                                Task { await store.enable(addon) }
                            } label: {
                                LabeledContent {
                                    Text("Enable")
                                } label: {
                                    Text(verbatim: addon.name)
                                }
                            }
                        }
                    }
                }
                if store.phase == .ready && !(store.addons.isEmpty && store.disabledAddons.isEmpty) {
                    Section {
                        NavigationLink(value: Route.addonHealth) {
                            Label("Addon health", systemImage: "waveform.path.ecg")
                        }
                    } footer: {
                        Text("Response times, failure rates and last errors")
                    }
                }
                Section {
                    Picker("Play sources in", selection: $sourcePlayer) {
                        ForEach(SourcePlayerChoice.all, id: \.rawValue) { choice in
                            Text(tr(choice.label)).tag(choice.rawValue)
                        }
                    }
                    Toggle("HDR output in mpv (test)", isOn: $mpvHDROutput)
                } header: {
                    Text("Playback")
                } footer: {
                    Text(playbackFooter)
                }
                Section("Add an addon") {
                    TextField("https:// or stremio:// link", text: $link)
                        .textContentType(.URL)
                        .autocorrectionDisabled()
                    Button(installing ? tr("Installing…") : tr("Install")) {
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
                            .announced(error)
                    }
                }
            }
            .fetchRoutes($path)
        }
        .fullScreenCover(item: $configuring) { request in
            AddonConfigureView(addon: request.addon, configureUrl: request.url)
        }
        .fullScreenCover(item: $askingPin) { request in
            PinEntryView(profile: request.profile, purpose: .addons) {
                askingPin = nil
                Task { await store.syncAccount() }
            }
        }
    }

    private func addonSection(_ addon: AddonSummary, index: Int) -> some View {
        Section(addon.name) {
            if addon.catalogs.isEmpty {
                Text("No catalogs").foregroundStyle(.secondary)
            }
            ForEach(addon.catalogs, id: \.self) { (catalog: CatalogSummary) in
                NavigationLink(value: Route.catalog(catalog)) {
                    Label(catalog.name, systemImage: catalog.type == "series" ? "tv" : "film")
                }
            }
            HStack(spacing: 30) {
                // Their order is an Advanced control, as on the Android TV.
                if !store.isEssential {
                    Button("Move up") { store.move(addon, by: -1) }
                        .disabled(index == 0)
                    Button("Move down") { store.move(addon, by: 1) }
                        .disabled(index == store.addons.count - 1)
                }
                if let url = store.kit.addonConfigureUrl(addonId: addon.id) {
                    Button("Configure") { configuring = ConfigureRequest(addon: addon, url: url) }
                }
                Button("Disable") { store.disable(addon) }
                Button("Remove", role: .destructive) { store.remove(addon) }
            }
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
        let found = installed.isEmpty ? tr("Neither Infuse nor VLC is installed.") : tr("Installed: %@.", installed.joined(separator: ", "))
        return tr("Fetch plays MKV, MP4 and HLS sources itself. Progress in another player isn't saved to Continue Watching.") + " " + found
    }

    private var versionLine: String {
        let name = Bundle.main.object(forInfoDictionaryKey: "FetchVersionName") as? String
        return tr("Version %@ · Apple TV preview", name ?? "?")
    }
}

/// An addon's Configure screen, asked for from its section.
private struct ConfigureRequest: Identifiable {
    let addon: AddonSummary
    let url: String
    var id: String { addon.id }
}
