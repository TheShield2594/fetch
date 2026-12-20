import SwiftUI

/// Settings › Configure from phone (#1631): a QR code for the phone setup page, which adds or
/// removes the open profile's addons and backs up or restores this Apple TV. The page works while
/// this screen is open, as the Android TV's; an addon sent from the phone is installed only once
/// it is accepted here.
struct PhoneSetupView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var server: PhoneSetupServer?

    var body: some View {
        Group {
            if let server {
                PhoneSetupPanel(server: server)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Configure from phone")
        .onAppear {
            guard server == nil else { return }
            let started = PhoneSetupServer(store: store)
            started.start()
            server = started
        }
        .onDisappear {
            server?.stop()
            server = nil
        }
    }
}

private struct PhoneSetupPanel: View {
    @ObservedObject var server: PhoneSetupServer

    var body: some View {
        HStack(spacing: 80) {
            switch server.state {
            case .starting:
                ProgressView()
            case .running(let url):
                if let image = QRCode.image(for: url) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 400, height: 400)
                        .padding(20)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                }
                VStack(alignment: .leading, spacing: 24) {
                    Text("Add or remove this profile's addons, or back up and restore this Apple TV.")
                        .font(.title3)
                    Text(server.pairedPhones > 0
                        ? tr("A phone is connected. To connect another, open this screen again.")
                        : tr("Scan with your phone. The code works once; the page stays open while this screen is."))
                        .foregroundStyle(.secondary)
                    Text("Your phone must be on the same network as this TV.")
                        .foregroundStyle(.secondary)
                    Text(verbatim: url.components(separatedBy: "?").first ?? url)
                        .font(.callout.monospaced())
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: 900, alignment: .leading)
            case .noNetwork:
                Text("Connect this Apple TV to your network first.")
                    .foregroundStyle(.secondary)
            case .failed:
                Text("Couldn’t start the phone connection. Restart Fetch and try again.")
                    .foregroundStyle(.secondary)
            }
        }
        .padding(60)
        .alert(
            "Install this addon from your phone?",
            // Its buttons answer it (Menu is Decline); the next addon then shows by itself.
            isPresented: Binding(get: { server.pendingAddon != nil }, set: { _ in }),
            presenting: server.pendingAddon
        ) { _ in
            Button("Install") { server.answer(install: true) }
            Button("Cancel", role: .cancel) { server.answer(install: false) }
        } message: { proposal in
            Text(verbatim: proposal.url + "\n\n") + Text("Addons are run by whoever made them. Install only ones you trust.")
        }
    }
}
