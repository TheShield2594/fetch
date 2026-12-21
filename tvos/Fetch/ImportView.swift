import FetchShared
import SwiftUI

/// Settings › Import from another source, as on the Android TV: copies the watch history and
/// resume points of another place the profile has (the Fetch website, Trakt, Simkl, MDBList or
/// this Apple TV) into its source of truth. Marks are only added and resume points are copied
/// unless the target has a newer one; nothing is removed. A Stremio account is always offered:
/// it signs in with a link code approved on a phone, is read once, and is signed out again.
struct ImportView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var choices: ImportChoices?
    @State private var running: String?
    @State private var result: ImportSummary?
    @State private var failure: (source: String, target: String)?
    /// The Stremio sign-in under way: the code shown while it waits for a phone to approve it.
    @State private var stremioCode: StremioCodeSummary?
    @State private var stremioWaiting = false
    @State private var stremioTask: Task<Void, Never>?
    @State private var stremioError: String?

    init() {}

    var body: some View {
        List {
            if let choices {
                let target = tr(choices.target.name)
                Section {
                    ForEach(choices.sources, id: \.id) { place in
                        Button {
                            store.runGuarded { Task { await run(place, into: choices.target) } }
                        } label: {
                            HStack {
                                Text(tr(place.name))
                                if running == place.id {
                                    Spacer()
                                    Text("Importing…").foregroundStyle(.secondary)
                                    ProgressView()
                                }
                            }
                        }
                        .disabled(running != nil)
                    }
                } header: {
                    Text(tr("Import into %@", target))
                } footer: {
                    Text(tr("Titles watched there are marked watched in %1$@. Resume points are copied unless %1$@ has a newer one. Nothing is removed.", target))
                }
                Section {
                    // Always offered: a Stremio account can be imported without connecting anything.
                    Button {
                        store.runGuarded { startStremio() }
                    } label: {
                        HStack {
                            Text("Stremio account")
                            if running == ImportPlaces.shared.STREMIO {
                                Spacer()
                                Text("Importing…").foregroundStyle(.secondary)
                                ProgressView()
                            }
                        }
                    }
                    .disabled(running != nil)
                }
            }
        }
        .navigationTitle("Import")
        .onDisappear { stremioTask?.cancel() }
        .fullScreenCover(isPresented: $stremioWaiting, onDismiss: { stremioTask?.cancel() }) {
            StremioLinkView(code: stremioCode) { stremioTask?.cancel() }
        }
        .alert(
            "Stremio account",
            isPresented: Binding(get: { stremioError != nil }, set: { if !$0 { stremioError = nil } })
        ) {
            Button("Try again") { startStremio() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(stremioError ?? "")
        }
        .onAppear { choices = store.kit.importChoices() }
        .alert(
            "Import finished",
            isPresented: Binding(get: { result != nil }, set: { if !$0 { result = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(result.map(summary) ?? "")
        }
        .alert(
            "Import failed",
            isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })
        ) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(failure.map { tr("Fetch couldn’t read %1$@ or write to %2$@. Check that both are connected and try again.", $0.source, $0.target) } ?? "")
        }
    }

    private func run(_ place: ImportPlace, into target: ImportPlace) async {
        running = place.id
        defer {
            running = nil
            choices = store.kit.importChoices()
        }
        do {
            result = try await store.kit.importHistory(from: place.id)
            store.didImport()
        } catch is CancellationError {
            return
        } catch {
            failure = (tr(place.name), tr(target.name))
        }
    }

    /// Shows a Stremio link code and waits for a phone to approve it; the import then runs by
    /// itself, as on the Android TV.
    private func startStremio() {
        stremioTask?.cancel()
        stremioError = nil
        stremioCode = nil
        stremioTask = Task {
            stremioWaiting = true
            running = ImportPlaces.shared.STREMIO
            defer {
                running = nil
                stremioWaiting = false
                stremioCode = nil
                choices = store.kit.importChoices()
            }
            do {
                let code = try await store.kit.stremioLinkCode()
                if Task.isCancelled { return }
                stremioCode = code
                let summary = try await store.kit.importFromStremio(code: code.code)
                stremioWaiting = false
                result = summary
                store.didImport()
            } catch is CancellationError {
                return
            } catch let error as FetchError {
                if Task.isCancelled { return }
                stremioError = tr(error.message)
            } catch {
                if Task.isCancelled { return }
                stremioError = tr("Couldn’t reach Stremio. Check your connection and try again.")
            }
        }
    }

    /// The Android TV's summary lines: where from and into, then each count.
    private func summary(_ summary: ImportSummary) -> String {
        let target = tr(summary.target.name)
        var lines = [
            tr("From %1$@ into %2$@", tr(summary.source.name), target),
            tr("Watched: %1$@ imported, %2$@ skipped", String(summary.watchedImported), String(summary.watchedSkipped)),
            tr("Resume points: %1$@ imported, %2$@ skipped", String(summary.progressImported), String(summary.progressSkipped)),
        ]
        if summary.failed > 0 {
            lines.append(tr("Not accepted by %1$@: %2$@", target, String(summary.failed)))
        }
        if summary.unreadable > 0 {
            lines.append(tr("Episode history for %1$@ shows couldn’t be read: none of your sources had their episode list. Their last watched episode was still imported where Fetch could tell which it was.", String(summary.unreadable)))
        }
        if summary.signOutUnconfirmed {
            lines.append(tr("Stremio didn’t confirm the sign-out. The import still finished."))
        }
        return lines.joined(separator: "\n")
    }
}

/// The Stremio sign-in, as the Android TV's StremioLinkDialog: a QR code of the approval page,
/// the code itself, and how long it waits. Menu or Cancel stops waiting.
private struct StremioLinkView: View {
    let code: StremioCodeSummary?
    let onCancel: () -> Void

    var body: some View {
        VStack(spacing: 32) {
            Text("Stremio account").font(.title2.bold())
            if let code {
                if let image = QRCode.image(for: code.link) {
                    Image(uiImage: image)
                        .interpolation(.none)
                        .resizable()
                        .frame(width: 340, height: 340)
                        .padding(16)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 16))
                        .accessibilityLabel(Text("Stremio sign-in QR code"))
                }
                Text(verbatim: code.code).font(.system(size: 56, weight: .bold, design: .monospaced))
                Text(verbatim: code.link).foregroundStyle(.secondary)
                Text("Scan the code or open the link on your phone, sign in to Stremio and approve. Fetch reads your Stremio library once, then signs out.")
                    .frame(maxWidth: 900)
                    .multilineTextAlignment(.center)
                HStack(spacing: 16) {
                    ProgressView()
                    Text("Waiting for you to approve on your phone…").foregroundStyle(.secondary)
                }
            } else {
                ProgressView()
            }
            Button("Cancel", role: .cancel, action: onCancel)
        }
        .padding(60)
        .onExitCommand(perform: onCancel)
    }
}
