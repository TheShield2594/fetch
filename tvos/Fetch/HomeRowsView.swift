import FetchShared
import SwiftUI

/// Settings › Home rows: which of Home's rows show, as the Android TV's Home rows list. Each
/// choice is saved to the profile's Home layout on the Fetch website, which the Android TV and
/// the website follow too.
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
                                    Text(verbatim: row.name)
                                    Text(verbatim: detail(row)).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                            .disabled(saving != nil)
                            .contextMenu {
                                // The addons' catalogs move among themselves, as the Android TV's catalog order.
                                if row.addonName != nil && !followsAddons {
                                    Button("Move up") { move(row, by: -1) }
                                    Button("Move down") { move(row, by: 1) }
                                }
                            }
                        }
                    } footer: {
                        Text("Rows turned off stay off Home on every device of this profile, and on the Fetch website.")
                            + Text(verbatim: " ")
                            + Text("Hold Select on an addon’s catalog to move it up or down.")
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

    private var followsAddons: Bool { store.kit.homeRowsFollowAddons() }

    private func move(_ row: HomeRowChoice, by offset: Int32) {
        guard saving == nil else { return }
        saving = row.key
        Task {
            do {
                rows = try await store.kit.bridge { completion in
                    store.kit.moveHomeRow(key: row.key, by: offset, completion: completion)
                }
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
