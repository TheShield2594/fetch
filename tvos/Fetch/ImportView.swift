import FetchShared
import SwiftUI

/// Settings › Import from another source, as on the Android TV: copies the watch history and
/// resume points of another place the profile has (the Fetch website, Trakt, Simkl, MDBList or
/// this Apple TV) into its source of truth. Marks are only added and resume points are copied
/// unless the target has a newer one; nothing is removed.
struct ImportView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var choices: ImportChoices?
    @State private var running: String?
    @State private var result: ImportSummary?
    @State private var failure: (source: String, target: String)?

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
            }
        }
        .navigationTitle("Import from another source")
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
        return lines.joined(separator: "\n")
    }
}
