import FetchShared
import SwiftUI

/// Settings › Media servers: the open profile's Jellyfin, Emby and Plex servers, as on the
/// Android TV and desktop apps. Their copies of a title join its sources (ranked first by
/// "Prefer my own library"), their libraries add "Recently added" rows to Home, and playback
/// tells the server where you stopped.
struct MediaServersSection: View {
    @EnvironmentObject private var store: AddonStore
    @State private var adding: ServerKindChoice?
    @State private var qualityKbps: Int32 = 0

    var body: some View {
        Section {
            ForEach(store.mediaServers, id: \.id) { server in
                NavigationLink {
                    MediaServerDetailView(serverId: server.id)
                } label: {
                    LabeledContent(server.label, value: server.enabled ? server.userName : tr("Off"))
                }
            }
            Button("Add Jellyfin server") { adding = .jellyfin }
            Button("Add Emby server") { adding = .emby }
            Button("Connect Plex") { adding = .plex }
            if let error = store.mediaServerError {
                Text(tr(error)).foregroundStyle(.secondary)
            }
        } header: {
            Text("Media servers")
        } footer: {
            Text(store.mediaServers.isEmpty
                ? tr("Sign in to your own Jellyfin, Emby or Plex server to play its files and see what was added lately on Home.")
                : tr("Your servers' copies of a title are listed first among its sources. Kept for this profile on this Apple TV."))
        }
        .fullScreenCover(item: $adding) { kind in
            switch kind {
            case .plex:
                PlexLinkView { store.refreshMediaServers() }
            case .jellyfin, .emby:
                MediaServerSignInView(kind: kind) { store.refreshMediaServers() }
            }
        }
        if !store.mediaServers.isEmpty {
            Section {
                Picker(selection: Binding(get: { qualityKbps }, set: { kbps in
                    qualityKbps = kbps
                    store.kit.chooseMediaServerQuality(kbps: kbps)
                })) {
                    ForEach(store.kit.mediaServerQualityOptions.map(\.int32Value), id: \.self) { kbps in
                        Text(verbatim: kbps == 0 ? tr("Original") : tr("%@ Mbps", String(kbps / 1000))).tag(kbps)
                    }
                } label: {
                    Text("Media server quality")
                }
                .onAppear { qualityKbps = store.kit.mediaServerQualityKbps }
            } footer: {
                Text("Original plays the file as it is. A limit makes the server transcode, for slow connections.")
            }
        }
    }
}

/// The kinds of server Settings can add.
enum ServerKindChoice: String, Identifiable {
    case jellyfin, emby, plex

    var id: String { rawValue }

    var name: String {
        switch self {
        case .jellyfin: "Jellyfin"
        case .emby: "Emby"
        case .plex: "Plex"
        }
    }
}

/// Jellyfin and Emby: the server's address, a user name and password.
struct MediaServerSignInView: View {
    let kind: ServerKindChoice
    let onConnected: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var address = ""
    @State private var user = ""
    @State private var password = ""
    @State private var message: String?
    @State private var connecting = false
    @State private var connectTask: Task<Void, Never>?

    var body: some View {
        VStack(spacing: 40) {
            Text(tr("Add %@ server", kind.name)).font(.title.bold())
            VStack(spacing: 24) {
                TextField("Address, like 192.168.1.20:8096", text: $address)
                    .keyboardType(.URL)
                    .textContentType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                TextField("User name", text: $user)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                SecureField("Password", text: $password)
                    .textContentType(.password)
            }
            .disabled(connecting)
            .frame(maxWidth: 1000)
            if let message {
                Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
            }
            HStack(spacing: 40) {
                Button(connecting ? tr("Signing in…") : tr("Sign in")) {
                    connectTask?.cancel()
                    connectTask = Task { await connect() }
                }
                .disabled(connecting || address.trimmingCharacters(in: .whitespaces).isEmpty || user.trimmingCharacters(in: .whitespaces).isEmpty)
                Button("Cancel") {
                    connectTask?.cancel()
                    dismiss()
                }
            }
        }
        .padding(80)
        .onDisappear { connectTask?.cancel() }
    }

    private func connect() async {
        connecting = true
        message = nil
        defer { connecting = false }
        do {
            _ = try await store.kit.connectMediaServer(kind: kind.rawValue, address: address, user: user, password: password)
            // Cancelled just as it succeeded: the server is saved, so the lists still need it.
            guard !Task.isCancelled else {
                onConnected()
                return
            }
            dismiss()
            onConnected()
        } catch is CancellationError {
            return
        } catch {
            message = error.localizedDescription
        }
    }
}

/// Plex: a code to enter at plex.tv/link (or by QR code), then every server the account reaches.
struct PlexLinkView: View {
    let onConnected: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var code: PlexCode?
    @State private var message: String?
    /// Bumped by Try again, which restarts the sign-in (its task is keyed by it).
    @State private var attempt = 0
    @State private var running = true

    var body: some View {
        VStack(spacing: 40) {
            Text("Connect Plex").font(.title.bold())
            if let code {
                HStack(spacing: 80) {
                    if let image = QRCode.image(for: code.url) {
                        Image(uiImage: image)
                            .interpolation(.none)
                            .resizable()
                            .frame(width: 360, height: 360)
                            .padding(20)
                            .background(Color.white)
                            .clipShape(RoundedRectangle(cornerRadius: 16))
                    }
                    VStack(alignment: .leading, spacing: 24) {
                        Text("Scan the code, or open plex.tv/link on your phone or computer, sign in to Plex and enter:")
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: 800, alignment: .leading)
                        Text(code.code)
                            .font(.system(size: 96, weight: .bold, design: .monospaced))
                            .tracking(12)
                        Text(tr("The code works for about %@ minutes.", String(max(1, Int(code.expiresInSeconds) / 60))))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            } else if running {
                ProgressView()
            }
            if let message {
                Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
            }
            HStack(spacing: 40) {
                if !running {
                    Button("Try again") { attempt += 1 }
                }
                Button("Cancel") { dismiss() }
            }
        }
        .padding(80)
        // Cancelled when the view goes away or Try again starts another.
        .task(id: attempt) { await link() }
    }

    private func link() async {
        running = true
        code = nil
        message = nil
        let mine = attempt
        do {
            _ = try await store.kit.connectPlex { if attempt == mine { code = $0 } }
            guard attempt == mine else { return }
            dismiss()
            onConnected()
        } catch is CancellationError {
            return
        } catch {
            guard attempt == mine else { return }
            code = nil
            message = error.localizedDescription
            running = false
        }
    }
}

/// One server: on or off, which libraries are searched and shown, and removing it.
struct MediaServerDetailView: View {
    let serverId: String

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var confirmRemove = false
    @State private var reloading = false
    @State private var message: String?

    var body: some View {
        if let server = store.mediaServers.first(where: { $0.id == serverId }) {
            List {
                Section {
                    LabeledContent("Address", value: server.address)
                    LabeledContent("Signed in as", value: server.userName)
                    Toggle("Use this server", isOn: Binding(
                        get: { server.enabled },
                        set: { store.setMediaServer(server, enabled: $0) }
                    ))
                    if let error = store.mediaServerError {
                        Text(tr(error)).foregroundStyle(.secondary)
                    }
                }
                Section {
                    ForEach(server.libraries, id: \.id) { library in
                        Toggle(library.name, isOn: Binding(
                            get: { library.selected },
                            set: { store.setLibrary(library, of: server, picked: $0) }
                        ))
                    }
                    Button(reloading ? tr("Reading libraries…") : tr("Read libraries again")) {
                        Task { await reload(server) }
                    }
                    .disabled(reloading)
                    if let message {
                        Text(tr(message)).foregroundStyle(.secondary)
                    }
                } header: {
                    Text("Libraries")
                } footer: {
                    Text("Picked libraries are searched for sources and get a Recently added row on Home.")
                }
                Section {
                    Button(tr("Remove %@", server.name), role: .destructive) { confirmRemove = true }
                }
            }
            .navigationTitle(server.label)
            .alert(tr("Remove %@?", server.name), isPresented: $confirmRemove) {
                Button("Remove", role: .destructive) {
                    store.removeMediaServer(server)
                    if store.mediaServerError == nil { dismiss() }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This profile stops using its files and rows. Sign in again to bring it back.")
            }
        } else {
            Text("This server was removed.").foregroundStyle(.secondary)
        }
    }

    private func reload(_ server: MediaServerSummary) async {
        reloading = true
        message = nil
        defer { reloading = false }
        do {
            _ = try await store.kit.reloadLibraries(of: server)
            store.refreshMediaServers()
        } catch is CancellationError {
            return
        } catch {
            message = error.localizedDescription
        }
    }
}
