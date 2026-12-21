import FetchShared
import SwiftUI

/// Addons › Configure, as the Android TV's: one QR code opens the addon's own configuration page
/// on a phone, the other the phone setup page, which sends the new install link back. The link
/// takes the addon's place once accepted here. The page works while this screen is open.
struct AddonConfigureView: View {
    let addon: AddonSummary
    let configureUrl: String

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var server: PhoneSetupServer?

    var body: some View {
        VStack(spacing: 40) {
            Text(tr("Configure %@", addon.name)).font(.title2.bold())
            if let server {
                AddonConfigurePanel(server: server, configureUrl: configureUrl)
            } else {
                ProgressView()
            }
            Button("Close") { dismiss() }
        }
        .padding(60)
        .onAppear {
            guard server == nil else { return }
            let started = PhoneSetupServer(
                store: store,
                configuring: .init(addonId: addon.id, name: addon.name, configureUrl: configureUrl)
            )
            started.start()
            server = started
        }
        .onDisappear {
            server?.stop()
            server = nil
        }
    }
}

private struct AddonConfigurePanel: View {
    @ObservedObject var server: PhoneSetupServer
    let configureUrl: String

    var body: some View {
        VStack(spacing: 30) {
            HStack(alignment: .top, spacing: 80) {
                step("1. Scan to open its configuration page on your phone", url: configureUrl)
                switch server.state {
                case .running(let url):
                    step("2. Scan to send the new link back to this TV", url: url)
                case .starting:
                    ProgressView()
                case .noNetwork:
                    Text("Connect this Apple TV to your network first.").foregroundStyle(.secondary)
                case .failed:
                    Text("After saving, paste the install link into the box at the top of this screen.")
                        .foregroundStyle(.secondary)
                }
            }
            Text("After saving, copy the install link the page gives you and send it from step 2.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .alert(
            "Install this addon from your phone?",
            isPresented: Binding(get: { server.pendingAddon != nil }, set: { _ in }),
            presenting: server.pendingAddon
        ) { _ in
            Button("Install") { server.answer(install: true) }
            Button("Cancel", role: .cancel) { server.answer(install: false) }
        } message: { proposal in
            Text(verbatim: proposal.url + "\n\n") + Text("Addons are run by whoever made them. Install only ones you trust.")
        }
    }

    private func step(_ title: LocalizedStringKey, url: String) -> some View {
        VStack(spacing: 20) {
            if let image = QRCode.image(for: url) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 340, height: 340)
                    .padding(16)
                    .background(Color.white)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
            }
            Text(title).frame(maxWidth: 500).multilineTextAlignment(.center)
        }
    }
}
