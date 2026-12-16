import FetchShared
import SwiftUI

/// Settings › Trakt: connect the open profile, as on the Android TV app. While connected, what
/// you watch scrobbles to Trakt, and Trakt's resume points and Next Up fill Continue Watching
/// when it is the profile's watch progress source.
struct TraktSection: View {
    @EnvironmentObject private var store: AddonStore
    @State private var connecting = false
    @State private var confirmSignOut = false

    var body: some View {
        Section {
            if !store.traktAvailable {
                Text("This build of Fetch has no Trakt client id.").foregroundStyle(.secondary)
            } else if store.traktConnected {
                LabeledContent("Account", value: store.traktUser ?? "Connected")
                Button("Disconnect Trakt", role: .destructive) { confirmSignOut = true }
            } else {
                Button("Connect Trakt") { connecting = true }
            }
        } header: {
            Text("Trakt")
        } footer: {
            Text(store.traktConnected
                ? "What you watch on this profile scrobbles to Trakt. Continue Watching takes Trakt's progress when it is your watch progress source (Settings › Tracking on your Fetch website or TV)."
                : "Connect Trakt to scrobble what you watch and bring your Trakt progress into Continue Watching.")
        }
        .alert("Disconnect Trakt?", isPresented: $confirmSignOut) {
            Button("Disconnect", role: .destructive) { store.signOutOfTrakt() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This profile stops scrobbling to Trakt, and Trakt's progress leaves Continue Watching.")
        }
        .fullScreenCover(isPresented: $connecting) {
            TraktSignInView { Task { await store.didConnectTrakt() } }
        }
    }
}

/// Trakt's device sign-in: a code to enter at trakt.tv/activate (or by QR code), waited for here.
struct TraktSignInView: View {
    let onConnected: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var code: TraktCode?
    @State private var message: String?
    /// Bumped by Try again, which restarts the sign-in (its task is keyed by it).
    @State private var attempt = 0
    @State private var running = true

    var body: some View {
        VStack(spacing: 40) {
            Text("Connect Trakt").font(.title.bold())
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
            _ = try await store.kit.connectTrakt { if attempt == mine { code = $0 } }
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

    private func codePanel(_ code: TraktCode) -> some View {
        HStack(spacing: 80) {
            // Trakt's activation page takes the code in its address, as the Android TV app's QR does.
            if let image = QRCode.image(for: "https://trakt.tv/activate/\(code.userCode)") {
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
