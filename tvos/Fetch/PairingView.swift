import CoreImage.CIFilterBuiltins
import UIKit
import FetchShared
import SwiftUI

/// First run: sign in to a Fetch website so profiles, addons and watch progress follow it, or
/// carry on without one.
struct WelcomeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var pairing = false
    /// Carrying on without a website: the Android TV's first-run step for adding sources from a phone.
    @State private var addingSources = false

    var body: some View {
        if addingSources {
            FirstRunSourcesView { Task { await store.skipWelcome() } }
        } else {
            welcome
        }
    }

    private var welcome: some View {
        VStack(spacing: 50) {
            Image("Mark").resizable().scaledToFit().frame(height: 140)
            Text("Welcome to Fetch").font(.largeTitle.bold())
            Text("Sign in with your Fetch website to bring your profiles, addons, Home layout and watch progress to this Apple TV.")
                .font(.title3)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 1100)
            HStack(spacing: 40) {
                Button("Sign in") { pairing = true }
                Button("Not now") { addingSources = true }
            }
        }
        .padding(80)
        .fullScreenCover(isPresented: $pairing) {
            PairingView { Task { await store.didPair() } }
        }
    }
}

/// First run without a website, as the Android TV's sources step: a QR code for the phone setup
/// page, where an addon's link is pasted and then confirmed here. Skipped, it can be done later in
/// Settings › Configure from phone.
struct FirstRunSourcesView: View {
    let onDone: () -> Void

    @EnvironmentObject private var store: AddonStore
    @State private var server: PhoneSetupServer?

    var body: some View {
        VStack(spacing: 40) {
            Text("Choose where Fetch finds things to play").font(.title.bold())
            if let server {
                FirstRunSourcesPanel(server: server)
            } else {
                ProgressView()
            }
            Button("Continue") {
                server?.stop()
                onDone()
            }
        }
        .padding(80)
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

private struct FirstRunSourcesPanel: View {
    @ObservedObject var server: PhoneSetupServer

    var body: some View {
        HStack(alignment: .center, spacing: 80) {
            switch server.state {
            case .running(let url):
                if let image = QRCode.image(for: url) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 360, height: 360)
                        .padding(16)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                        .accessibilityLabel(Text("Phone setup code"))
                }
            case .starting:
                ProgressView()
            case .noNetwork, .failed:
                Text("Connect this Apple TV to your network first.").foregroundStyle(.secondary)
            }
            VStack(alignment: .leading, spacing: 20) {
                Text(verbatim: "1. ") + Text("Scan with your phone camera")
                Text(verbatim: "2. ") + Text("Open Addons and paste a source’s link")
                Text(verbatim: "3. ") + Text("Confirm it here on the TV")
                Text("Your phone must be on the same Wi-Fi as this TV. You can also do this later in Settings.")
                    .foregroundStyle(.secondary)
                Text("Ratings, tracking and debrid sign-ins are in Settings whenever you want them.")
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: 900, alignment: .leading)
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
}

/// Pairs this Apple TV with a Fetch website: a code confirmed at watchfetch.tv (or by QR code)
/// from any website, or a website's own address when the hub is unavailable or switched off.
struct PairingView: View {
    let onPaired: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var code: PairingCode?
    @State private var message: String?
    @State private var byAddress = false
    @State private var address = ""
    /// Bumped whenever an attempt is dropped (mode change, a new code), so its late answers are ignored.
    @State private var attempt = 0
    /// Pairing by address, while it runs.
    @State private var addressTask: Task<Void, Never>?
    /// The hub attempt ended without pairing: nothing runs until the viewer tries again.
    @State private var hubStopped = false

    var body: some View {
        VStack(spacing: 40) {
            Text("Sign in to your Fetch website").font(.title.bold())
            if byAddress && code == nil {
                addressForm
            } else if let code, let address = code.confirmAddress {
                confirmPanel(address)
            } else if let code {
                codePanel(code)
            } else if hubStopped {
                Button("Try again", action: restart)
            } else {
                ProgressView()
            }
            if let message {
                Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
            }
            HStack(spacing: 40) {
                if byAddress {
                    Button("Use a code instead") {
                        byAddress = false
                        restart()
                    }
                } else {
                    Button("Enter the website's address") {
                        byAddress = true
                        // Ends the hub attempt (its task is keyed by the attempt).
                        restart()
                    }
                }
                Button("Cancel") {
                    // Ends the hub attempt too, before its address was accepted.
                    store.kit.answerPairing(accept: false)
                    addressTask?.cancel()
                    dismiss()
                }
            }
        }
        .padding(80)
        .task(id: attempt) {
            guard !byAddress else { return }
            await pairThroughHub(attempt)
        }
        .onDisappear { addressTask?.cancel() }
    }

    private var addressForm: some View {
        VStack(spacing: 30) {
            Text("The address you open your Fetch website at, such as fetch.example.com.")
                .foregroundStyle(.secondary)
            TextField("Website address", text: $address)
                .keyboardType(.URL)
                .textContentType(.URL)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .frame(maxWidth: 900)
                .onSubmit(startPairingWithAddress)
            Button(addressTask == nil ? tr("Continue") : tr("Connecting…"), action: startPairingWithAddress)
                .disabled(addressTask != nil || address.trimmingCharacters(in: .whitespaces).isEmpty)
        }
    }

    /// A website confirmed the code; nothing is sent to its address until someone accepts it here.
    private func confirmPanel(_ address: String) -> some View {
        VStack(spacing: 30) {
            Text("Your code was confirmed. Sign in to this address?").font(.title3)
            Text(verbatim: address).font(.title2.bold()).multilineTextAlignment(.center)
            Text("Only sign in if this is your Fetch website. If you don’t recognize the address, choose Cancel.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Sign in") { store.kit.answerPairing(accept: true) }
        }
        .frame(maxWidth: 1200)
    }

    private func codePanel(_ code: PairingCode) -> some View {
        HStack(spacing: 80) {
            if let link = code.link, let image = QRCode.image(for: link) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 360, height: 360)
                    .padding(20)
                    .background(Color.white)
                    .clipShape(RoundedRectangle(cornerRadius: 16))
            }
            VStack(alignment: .leading, spacing: 24) {
                if let server = code.connectingTo {
                    Text(tr("Confirmed. Signing in to %@…", server)).font(.title3)
                    ProgressView()
                } else {
                    Text(code.viaHub
                        ? tr("Scan the code, or open watchfetch.tv/link on your phone or computer, sign in to your Fetch website and enter:")
                        : tr("Scan the code, or open Devices on your Fetch website and enter:"))
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: 800, alignment: .leading)
                    Text(code.code)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .font(.system(size: 96, weight: .bold, design: .monospaced))
                        .tracking(12)
                    if code.viaHub {
                        Text("The QR code fills in the first eight characters. Type the last four yourself.")
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: 800, alignment: .leading)
                    }
                    Text(tr("The code works for about %@ minutes.", String(max(1, Int(code.expiresInSeconds) / 60))))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func restart() {
        addressTask?.cancel()
        addressTask = nil
        code = nil
        message = nil
        hubStopped = false
        attempt += 1
    }

    private func pairThroughHub(_ mine: Int) async {
        do {
            let result = try await store.kit.pairThroughHub { if attempt == mine { code = $0 } }
            guard attempt == mine else { return }
            finish(result)
        } catch is CancellationError {
            return
        } catch {
            guard attempt == mine else { return }
            message = error.localizedDescription
            hubStopped = true
        }
    }

    /// One attempt at a time; a new one, Cancel or a mode change ends it.
    private func startPairingWithAddress() {
        guard addressTask == nil, !address.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        let mine = attempt
        message = nil
        addressTask = Task {
            defer { if attempt == mine { addressTask = nil } }
            do {
                let result = try await store.kit.pair(address: address) { if attempt == mine { code = $0 } }
                guard attempt == mine, !Task.isCancelled else { return }
                finish(result)
            } catch is CancellationError {
                return
            } catch {
                guard attempt == mine else { return }
                message = error.localizedDescription
            }
        }
    }

    private func finish(_ result: PairingResult) {
        if result.paired {
            dismiss()
            onPaired()
            return
        }
        code = nil
        // Turned down with Cancel, which closed this already.
        if result.refused { return }
        if result.hubUnavailable {
            byAddress = true
            message = "watchfetch.tv couldn't be reached. Enter your website's address instead."
        } else if result.expired {
            message = "The code expired."
            if !byAddress { attempt += 1 }
        } else {
            message = result.message ?? "Pairing didn't work. Try again."
            if !byAddress { hubStopped = true }
        }
    }
}

enum QRCode {
    static func image(for text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cgImage = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cgImage)
    }
}
