import FetchShared
import SwiftUI

/// Settings › Home rows: which of Home's rows show, their order and the ones pinned to the top, as
/// the Android TV's Customise Home. Each choice is saved to the profile on the Fetch website, which
/// the Android TV and the website follow too.
struct HomeRowsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var rows: [HomeRowChoice]?
    @State private var error: String?
    /// The row being saved: its switch waits for the website.
    @State private var saving: String?
    @State private var saveError: String?

    var body: some View {
        List {
            if let rows {
                if rows.isEmpty {
                    Text("No home catalogs available yet.").foregroundStyle(.secondary)
                } else {
                    Section {
                        ForEach(rows, id: \.key) { row in
                            Toggle(isOn: Binding(get: { row.shown }, set: { save(row, shown: $0) })) {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(verbatim: row.builtIn ? tr(row.name) : row.name)
                                    Text(verbatim: detail(row)).font(.caption).foregroundStyle(.secondary)
                                    if row.pinned {
                                        Text("Pinned to the top of Home").font(.caption).foregroundStyle(.secondary)
                                    }
                                }
                            }
                            .disabled(saving != nil)
                            .contextMenu {
                                if row.canPin {
                                    Button(row.pinned ? tr("Unpin") : tr("Pin to top")) { togglePin(row) }
                                }
                                if row.canMoveUp {
                                    Button("Move up") { move(row, by: -1) }
                                }
                                if row.canMoveDown {
                                    Button("Move down") { move(row, by: 1) }
                                }
                            }
                        }
                    } footer: {
                        Text("Rows turned off stay off Home on every device of this profile, and on the Fetch website.")
                            + Text(verbatim: " ")
                            + Text("Hold Select on a row to pin or move it.")
                    }
                }
            } else if let error {
                Text(verbatim: tr(error)).foregroundStyle(.secondary)
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Home rows")
        .task(id: store.currentSlot) { await load() }
        .alert("Couldn’t save. Try again.", isPresented: Binding(get: { saveError != nil }, set: { if !$0 { saveError = nil } })) {
            Button("OK") {}
        } message: {
            Text(verbatim: saveError.map { tr($0) } ?? "")
        }
    }

    /// "Movie · Cinemeta" for a catalog, "Folder row" for a collection.
    private func detail(_ row: HomeRowChoice) -> String {
        ([tr(row.kind)] + [row.addonName].compactMap { $0 }).joined(separator: " · ")
    }

    private func load() async {
        rows = nil
        error = nil
        do {
            rows = try await store.kit.loadHomeRows()
        } catch is CancellationError {
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func move(_ row: HomeRowChoice, by offset: Int32) {
        change(row) { completion in store.kit.moveHomeRow(key: row.key, by: offset, completion: completion) }
    }

    private func togglePin(_ row: HomeRowChoice) {
        change(row) { completion in store.kit.toggleHomeRowPin(key: row.key, completion: completion) }
    }

    /// Saves one change to [row]; the kit answers the rows as they are then.
    private func change(_ row: HomeRowChoice, _ start: @escaping (@escaping ([HomeRowChoice]?, String?) -> Void) -> FetchShared.FetchRequest) {
        guard saving == nil else { return }
        saving = row.key
        Task {
            do {
                rows = try await store.kit.bridge(start)
                store.homeRowsChanged()
            } catch is CancellationError {
            } catch {
                saveError = error.localizedDescription
            }
            saving = nil
        }
    }

    private func save(_ row: HomeRowChoice, shown: Bool) {
        guard saving == nil, row.shown != shown else { return }
        saving = row.key
        Task {
            do {
                rows = try await store.kit.saveHomeRow(row.key, shown: shown)
                store.homeRowsChanged()
            } catch is CancellationError {
            } catch {
                saveError = error.localizedDescription
            }
            saving = nil
        }
    }
}
