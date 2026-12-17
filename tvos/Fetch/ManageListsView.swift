import FetchShared
import SwiftUI

/// Library › Manage lists, as on the Android TV: the profile's own lists on the Fetch website,
/// Trakt or MDBList ([source]), to create, edit (name, description, privacy), put in order (Trakt's) or
/// delete. [changed] runs after each change, so the Library shows the lists as they are now.
struct ManageListsView: View {
    let source: String
    let changed: () -> Void

    @EnvironmentObject private var store: AddonStore
    @State private var management: ListManagement?
    @State private var error: String?
    @State private var busy = false
    @State private var editing: ListEditing?
    @State private var deleting: ManagedList?

    var body: some View {
        NavigationStack {
            List {
                if let management {
                    Button("Create list") { editing = ListEditing(list: nil) }
                        .disabled(busy)
                    if management.lists.isEmpty {
                        Text("No personal lists yet.").foregroundStyle(.secondary)
                    }
                    ForEach(Array(management.lists.enumerated()), id: \.element.id) { index, list in
                        row(list, at: index, of: management)
                    }
                } else if error == nil {
                    ProgressView()
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
            }
            .navigationTitle(Text("Manage lists"))
        }
        .task { await load() }
        .sheet(item: $editing) { editing in
            if let management {
                ListEditorView(management: management, list: editing.list) { updated in
                    self.management = updated
                    changed()
                }
            }
        }
        .alert(tr("Delete “%@”?", deleting?.name ?? ""), isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })) {
            Button("Delete", role: .destructive) {
                if let list = deleting { Task { await apply { try await store.kit.deleteList(source: source, id: list.id) } } }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(tr("This removes the list and its items from %@. This can’t be undone.", management?.service ?? ""))
        }
    }

    private func row(_ list: ManagedList, at index: Int, of management: ListManagement) -> some View {
        Menu {
            Button("Edit") { editing = ListEditing(list: list) }
            if management.supportsReordering {
                Button("Move up") { Task { await apply { try await store.kit.moveList(source: source, id: list.id, up: true) } } }
                    .disabled(index == 0)
                Button("Move down") { Task { await apply { try await store.kit.moveList(source: source, id: list.id, up: false) } } }
                    .disabled(index == management.lists.count - 1)
            }
            Button("Delete", role: .destructive) { deleting = list }
        } label: {
            HStack {
                Text(verbatim: list.name)
                Spacer()
                Text(tr(ListPrivacy.shared.name(privacy: list.privacy))).foregroundStyle(.secondary)
            }
        }
        .disabled(busy)
    }

    private func load() async {
        do {
            management = try await store.kit.loadManagedLists(source: source)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }

    /// Makes one change and shows the lists as it leaves them.
    private func apply(_ change: () async throws -> ListManagement) async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            management = try await change()
            changed()
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// The list being edited, or a new one (nil).
private struct ListEditing: Identifiable {
    let list: ManagedList?
    var id: String { list?.id ?? "" }
}

/// Create list / Edit list: its name, description (the website's and Trakt's) and privacy.
private struct ListEditorView: View {
    let management: ListManagement
    let list: ManagedList?
    let saved: (ListManagement) -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var note: String
    @State private var privacy: String
    @State private var busy = false
    @State private var error: String?

    init(management: ListManagement, list: ManagedList?, saved: @escaping (ListManagement) -> Void) {
        self.management = management
        self.list = list
        self.saved = saved
        _name = State(initialValue: list?.name ?? "")
        _note = State(initialValue: list?.listDescription ?? "")
        _privacy = State(initialValue: list?.privacy ?? management.privacyOptions.first ?? "private")
    }

    var body: some View {
        NavigationStack {
            List {
                TextField(tr("Name"), text: $name)
                if management.supportsDescription {
                    TextField(tr("Description"), text: $note)
                }
                Section {
                    ForEach(management.privacyOptions, id: \.self) { option in
                        Button {
                            privacy = option
                        } label: {
                            HStack {
                                Text(tr(ListPrivacy.shared.name(privacy: option)))
                                Spacer()
                                if option == privacy {
                                    Image(systemName: "checkmark")
                                }
                            }
                        }
                    }
                } header: {
                    Text("Privacy")
                }
                Button(tr(busy ? "Saving…" : "Save")) { Task { await save() } }
                    .disabled(busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Cancel", role: .cancel) { dismiss() }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
            }
            .navigationTitle(tr(list == nil ? "Create list" : "Edit list"))
        }
    }

    private func save() async {
        busy = true
        error = nil
        defer { busy = false }
        do {
            let updated: ListManagement
            if let list {
                updated = try await store.kit.updateList(source: management.source, id: list.id, name: name, description: note, privacy: privacy)
            } else {
                updated = try await store.kit.createList(source: management.source, name: name, description: note, privacy: privacy)
            }
            saved(updated)
            dismiss()
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
