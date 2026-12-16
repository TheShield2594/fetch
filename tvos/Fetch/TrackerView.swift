import FetchShared
import SwiftUI

/// A tracking service a profile can connect, as on the Android TV app.
enum Tracker: String, Identifiable {
    case trakt, simkl, mdblist, anilist

    var id: String { rawValue }

    var name: String {
        switch self {
        case .trakt: "Trakt"
        case .simkl: "Simkl"
        case .mdblist: "MDBList"
        case .anilist: "AniList"
        }
    }

    /// The QR code's address. Trakt's activation page takes the code in its address, as the
    /// Android TV app's QR does; nothing documents a Simkl page that does, so its QR opens the
    /// PIN page and the code is typed there. MDBList's device page takes it as `user_code`.
    func qrAddress(for code: TrackerCode) -> String {
        switch self {
        case .trakt:
            return "https://trakt.tv/activate/\(code.userCode)"
        case .simkl, .anilist:
            return code.verificationUrl
        case .mdblist:
            guard var url = URLComponents(string: code.verificationUrl) else { return code.verificationUrl }
            url.queryItems = (url.queryItems ?? []) + [URLQueryItem(name: "user_code", value: code.userCode)]
            return url.string ?? code.verificationUrl
        }
    }

    /// What Settings says it does, connected or not.
    func footer(connected: Bool) -> String {
        switch self {
        case .trakt, .simkl:
            connected
                ? "What you watch on this profile scrobbles to \(name). Continue Watching takes \(name)'s progress when it is your watch progress source (Settings › Tracking on your Fetch website or TV)."
                : "Connect \(name) to scrobble what you watch and bring your \(name) progress into Continue Watching."
        case .mdblist:
            connected
                ? "Your MDBList watchlist and lists show on Home, and a title's page puts it on or off them. Ratings use the MDBList key from your Fetch website."
                : "Connect MDBList to see your watchlist and lists on Home, and add titles to them from their pages."
        case .anilist:
            connected
                ? "Finishing an anime episode on this profile moves its AniList entry forward. AniList never changes Continue Watching or watched marks."
                : "Connect AniList to keep your anime list up to date as you watch."
        }
    }

    /// What disconnecting stops.
    var disconnectMessage: String {
        switch self {
        case .trakt, .simkl: "This profile stops scrobbling to \(name), and \(name)'s progress leaves Continue Watching."
        case .mdblist: "Your MDBList watchlist and lists leave Home on this profile."
        case .anilist: "What this profile watches stops updating your AniList list."
        }
    }
}

/// Settings › Trakt, Simkl or MDBList: connect the open profile, as on the Android TV app. While
/// Trakt or Simkl is connected, what you watch scrobbles to it, "Mark watched" goes to its
/// history, and its resume points and Next Up fill Continue Watching when it is the profile's
/// watch progress source; MDBList brings its watchlist and lists to Home and the title pages.
struct TrackerSection: View {
    let tracker: Tracker

    @EnvironmentObject private var store: AddonStore
    @State private var connecting = false
    @State private var confirmSignOut = false

    var body: some View {
        let name = tracker.name
        let connected = store.isConnected(tracker)
        Section {
            if !store.isAvailable(tracker) {
                Text("This build of Fetch has no \(name) client id.").foregroundStyle(.secondary)
            } else if connected {
                LabeledContent("Account", value: store.userName(tracker) ?? "Connected")
                Button("Disconnect \(name)", role: .destructive) { confirmSignOut = true }
            } else {
                Button("Connect \(name)") { connecting = true }
            }
        } header: {
            Text(name)
        } footer: {
            Text(tracker.footer(connected: connected))
        }
        .alert("Disconnect \(name)?", isPresented: $confirmSignOut) {
            Button("Disconnect", role: .destructive) { store.signOut(of: tracker) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(tracker.disconnectMessage)
        }
        .fullScreenCover(isPresented: $connecting) {
            if tracker == .anilist {
                AniListSignInView { Task { await store.didConnect(tracker) } }
            } else {
                TrackerSignInView(tracker: tracker) { Task { await store.didConnect(tracker) } }
            }
        }
    }
}

/// A tracker's code sign-in: a code to enter at trakt.tv/activate, simkl.com/pin or mdblist.com
/// (or by QR code), waited for here.
struct TrackerSignInView: View {
    let tracker: Tracker
    let onConnected: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var code: TrackerCode?
    @State private var message: String?
    /// Bumped by Try again, which restarts the sign-in (its task is keyed by it).
    @State private var attempt = 0
    @State private var running = true

    var body: some View {
        VStack(spacing: 40) {
            Text("Connect \(tracker.name)").font(.title.bold())
            if let code {
                codePanel(code)
            } else if running {
                ProgressView()
            }
            if let message {
                Text(message).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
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
        .task(id: attempt) { await signIn() }
    }

    private func signIn() async {
        running = true
        code = nil
        message = nil
        let mine = attempt
        do {
            let onCode: (TrackerCode) -> Void = { if attempt == mine { code = $0 } }
            switch tracker {
            case .trakt: _ = try await store.kit.connectTrakt(onCode: onCode)
            case .simkl: _ = try await store.kit.connectSimkl(onCode: onCode)
            case .mdblist: _ = try await store.kit.connectMdbList(onCode: onCode)
            case .anilist: return // Signs in with a token: AniListSignInView.
            }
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

    private func codePanel(_ code: TrackerCode) -> some View {
        HStack(spacing: 80) {
            if let image = QRCode.image(for: tracker.qrAddress(for: code)) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 360, height: 360)
                    .padding(20)
                    .background(Color.white)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
            }
            VStack(alignment: .leading, spacing: 24) {
                Text("Scan the code, or open \(displayAddress(code.verificationUrl)) on your phone or computer and enter:")
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: 800, alignment: .leading)
                Text(code.userCode)
                    .font(.system(size: 96, weight: .bold, design: .monospaced))
                    .tracking(12)
                Text("The code works for about \(max(1, Int(code.expiresInSeconds) / 60)) minutes.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func displayAddress(_ url: String) -> String {
        url.replacingOccurrences(of: "https://", with: "").replacingOccurrences(of: "http://", with: "")
    }
}

/// AniList's sign-in, as on the Android TV app's phone page: AniList has no code to enter on a TV,
/// so the viewer signs in on their phone (by QR code), copies the token AniList then shows, and
/// pastes it here, from the phone's Apple TV keyboard.
struct AniListSignInView: View {
    let onConnected: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var token = ""
    @State private var message: String?
    @State private var connecting = false
    /// The connect in flight, cancelled with the view so a late answer can't connect after Cancel.
    @State private var connectTask: Task<Void, Never>?

    var body: some View {
        VStack(spacing: 40) {
            Text("Connect AniList").font(.title.bold())
            HStack(spacing: 80) {
                if let image = QRCode.image(for: store.kit.aniListSignInUrl) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 360, height: 360)
                        .padding(20)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                }
                VStack(alignment: .leading, spacing: 24) {
                    Text("1. Scan the code with your phone, sign in to AniList and approve Fetch.")
                    Text("2. AniList shows a long token. Copy all of it.")
                    Text("3. Select the field below. Your iPhone offers the Apple TV keyboard: paste the token there.")
                    TextField("Token from AniList", text: $token)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .disabled(connecting)
                }
                .foregroundStyle(.secondary)
                .frame(maxWidth: 900, alignment: .leading)
            }
            if let message {
                Text(message).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
            }
            HStack(spacing: 40) {
                Button(connecting ? "Connecting…" : "Connect") {
                    connectTask?.cancel()
                    connectTask = Task { await connect() }
                }
                    .disabled(connecting || token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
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
            _ = try await store.kit.connectAniList(token: token)
            guard !Task.isCancelled else { return }
            dismiss()
            onConnected()
        } catch is CancellationError {
            return
        } catch {
            message = error.localizedDescription
        }
    }
}
