import FetchShared
import SwiftUI

/// A tracking service a profile can connect, as on the Android TV app.
enum Tracker: String, Identifiable {
    case trakt, simkl, mdblist

    var id: String { rawValue }

    var name: String {
        switch self {
        case .trakt: "Trakt"
        case .simkl: "Simkl"
        case .mdblist: "MDBList"
        }
    }

    /// The QR code's address. Trakt's activation page takes the code in its address, as the
    /// Android TV app's QR does; nothing documents a Simkl page that does, so its QR opens the
    /// PIN page and the code is typed there. MDBList's device page takes it as `user_code`.
    func qrAddress(for code: TrackerCode) -> String {
        switch self {
        case .trakt:
            return "https://trakt.tv/activate/\(code.userCode)"
        case .simkl:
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
        }
    }

    /// What disconnecting stops.
    var disconnectMessage: String {
        switch self {
        case .trakt, .simkl: "This profile stops scrobbling to \(name), and \(name)'s progress leaves Continue Watching."
        case .mdblist: "Your MDBList watchlist and lists leave Home on this profile."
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
            TrackerSignInView(tracker: tracker) { Task { await store.didConnect(tracker) } }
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
