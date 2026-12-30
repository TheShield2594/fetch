import FetchShared
import SwiftUI

/// The profile's collections as the editor holds them, saved to the Fetch website after each
/// change (the kit applies a change again on top of another device's, if one saved meanwhile).
@MainActor
final class CollectionsEditorModel: ObservableObject {
    @Published var collections: [EditableCollection] = []
    @Published var loaded = false
    @Published var error: String?
    /// Goes up with each failure, so VoiceOver says the same words again.
    @Published private(set) var failures = 0
    @Published var busy = false
    private let store: AddonStore

    init(store: AddonStore) {
        self.store = store
    }

    var kit: FetchKit { store.kit }

    /// The last change asked for; each waits for the one before, so the list shown is the last saved.
    private var saving: Task<Void, Never>?

    /// Counts the changes asked for: a load that a change started during is out of date.
    private var changes = 0

    func load() async {
        // Every change asked for is saved before reading: one asked for while an earlier one
        // saved is waited for too.
        var before: Int
        repeat {
            before = changes
            await saving?.value
        } while changes != before
        do {
            let list = try await kit.loadEditableCollections()
            // A change saved meanwhile is newer than what this load read: its list stands.
            if changes == before { collections = list }
            error = nil
        } catch is CancellationError {
            return
        } catch {
            fail(error)
        }
        loaded = true
    }

    /// Saves one change after those before it; Home reads the collections again once it's on the website.
    func save(_ start: @escaping (@escaping ([EditableCollection]?, String?) -> Void) -> FetchShared.FetchRequest) {
        busy = true
        changes += 1
        let previous = saving
        let task = Task {
            await previous?.value
            do {
                collections = try await kit.editCollections(start)
                error = nil
                store.collectionsChanged()
            } catch is CancellationError {
            } catch {
                fail(error)
            }
        }
        saving = task
        Task {
            await task.value
            // Only once the last change asked for is saved.
            if saving == task {
                saving = nil
                busy = false
            }
        }
    }

    private func fail(_ problem: Error) {
        error = problem.localizedDescription
        failures += 1
    }

    func collection(_ id: String) -> EditableCollection? {
        collections.first { $0.id == id }
    }

    func folder(_ collectionId: String, _ folderId: String) -> EditableFolder? {
        collection(collectionId)?.folders.first { $0.id == folderId }
    }
}

/// Settings › Home folders, as the Android TV's editor: folder rows (collections) and their
/// folders, each folder's tile and the catalogs and TMDB sources its titles come from.
struct CollectionsEditorView: View {
    @EnvironmentObject private var store: AddonStore
    @StateObject private var model: CollectionsEditorModel
    @State private var naming = false
    @State private var newTitle = ""
    @State private var deleting: EditableCollection?

    init(store: AddonStore) {
        _model = StateObject(wrappedValue: CollectionsEditorModel(store: store))
    }

    var body: some View {
        List {
            Section {
                Button("New folder row") {
                    newTitle = ""
                    naming = true
                }
                .disabled(model.busy || !model.loaded)
                if model.loaded && model.collections.isEmpty && model.error == nil {
                    Text("No folder rows yet. Make one to group your catalogs into folders on Home.")
                        .foregroundStyle(.secondary)
                }
                if let error = model.error {
                    Text(verbatim: error).foregroundStyle(.red)
                }
            }
            if !model.collections.isEmpty {
                Section {
                    ForEach(model.collections, id: \.id) { collection in
                        NavigationLink {
                            CollectionEditor(model: model, collectionId: collection.id)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(verbatim: collection.title.isEmpty ? tr("Untitled folder row") : collection.title)
                                Text(verbatim: summary(collection)).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        .contextMenu {
                            rowMenu(collection)
                        }
                    }
                } footer: {
                    Text("Pinned folder rows show above Home’s catalogs. Press and hold a row to move, pin or delete it.")
                }
            }
        }
        .announced(model.error, count: model.failures)
        .navigationTitle("Home folders")
        .task { await model.load() }
        .alert("New folder row", isPresented: $naming) {
            TextField("Row title", text: $newTitle)
            Button("Save") {
                let title = newTitle
                model.save { done in model.kit.addCollection(title: title, completion: done) }
            }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Delete folder row?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })) {
            Button("Delete", role: .destructive) {
                if let id = deleting?.id {
                    model.save { done in model.kit.deleteCollection(id: id, completion: done) }
                }
                deleting = nil
            }
            Button("Cancel", role: .cancel) { deleting = nil }
        } message: {
            Text(tr("This will permanently delete \"%@\". This cannot be undone.", deleting?.title ?? ""))
        }
    }

    @ViewBuilder
    private func rowMenu(_ collection: EditableCollection) -> some View {
        let id: String = collection.id
        let pinned: Bool = collection.pinned
        let model: CollectionsEditorModel = self.model
        Button(pinned ? tr("Unpin") : tr("Pin above catalogs")) {
            model.save { done in model.kit.pinCollection(id: id, pinned: !pinned, completion: done) }
        }
        Button("Move up") {
            model.save { done in model.kit.moveCollection(id: id, by: -1, completion: done) }
        }
        Button("Move down") {
            model.save { done in model.kit.moveCollection(id: id, by: 1, completion: done) }
        }
        Button("Delete", role: .destructive) { deleting = collection }
    }

    private func summary(_ collection: EditableCollection) -> String {
        var parts = [trCount("%ld folders", collection.folders.count)]
        if collection.pinned { parts.insert(tr("Pinned"), at: 0) }
        return parts.joined(separator: " · ")
    }
}

/// One folder row: its title, whether it's pinned above the catalogs, and its folders.
private struct CollectionEditor: View {
    @ObservedObject var model: CollectionsEditorModel
    let collectionId: String
    @State private var title = ""
    @State private var naming = false
    @State private var newTitle = ""

    var body: some View {
        if let collection = model.collection(collectionId) {
            List {
                Section {
                    TextField("Row title", text: $title)
                        .onSubmit(rename)
                    Toggle("Pin above catalogs", isOn: Binding(get: { collection.pinned }, set: { pinned in
                        model.save { done in model.kit.pinCollection(id: collectionId, pinned: pinned, completion: done) }
                    }))
                    .disabled(model.busy)
                } footer: {
                    Text("Show this folder row above all regular Home catalogs. Pinned folder rows follow the order they were made in.")
                }
                Section {
                    Button("Add folder") {
                        newTitle = ""
                        naming = true
                    }
                    .disabled(model.busy)
                    ForEach(collection.folders, id: \.id) { folder in
                        NavigationLink {
                            FolderEditor(model: model, collectionId: collectionId, folderId: folder.id)
                        } label: {
                            HStack(spacing: 20) {
                                Text(verbatim: folder.emoji ?? "📁").font(.title2)
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(verbatim: folder.title.isEmpty ? tr("Untitled") : folder.title)
                                    Text(verbatim: folder.sources.map(\.title).joined(separator: ", "))
                                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                        }
                        .contextMenu {
                            Button("Move up") {
                                model.save { done in model.kit.moveFolder(collectionId: collectionId, folderId: folder.id, by: -1, completion: done) }
                            }
                            Button("Move down") {
                                model.save { done in model.kit.moveFolder(collectionId: collectionId, folderId: folder.id, by: 1, completion: done) }
                            }
                            Button("Delete", role: .destructive) {
                                model.save { done in model.kit.deleteFolder(collectionId: collectionId, folderId: folder.id, completion: done) }
                            }
                        }
                    }
                } header: {
                    Text("Folders")
                }
                if let error = model.error {
                    Text(verbatim: error).foregroundStyle(.red)
                }
            }
            .announced(model.error, count: model.failures)
            .navigationTitle("Edit folder row")
            .onAppear { title = collection.title }
            .alert("New folder", isPresented: $naming) {
                TextField("Folder title", text: $newTitle)
                Button("Save") {
                    let title = newTitle
                    model.save { done in model.kit.addFolder(collectionId: collectionId, title: title, completion: done) }
                }
                Button("Cancel", role: .cancel) {}
            }
        } else {
            MessageView(message: tr("This folder is no longer in your collections."))
        }
    }

    private func rename() {
        let title = title.trimmingCharacters(in: .whitespaces)
        guard !title.isEmpty, title != model.collection(collectionId)?.title else { return }
        model.save { done in model.kit.renameCollection(id: collectionId, title: title, completion: done) }
    }
}

/// One folder: its tile and the sources its titles come from.
private struct FolderEditor: View {
    @ObservedObject var model: CollectionsEditorModel
    let collectionId: String
    let folderId: String
    @State private var title = ""
    @State private var emoji = ""

    private static let shapes: [(String, String)] = [("poster", "Poster"), ("landscape", "Wide"), ("square", "Square")]

    var body: some View {
        if let folder = model.folder(collectionId, folderId) {
            List {
                Section {
                    TextField("Folder title", text: $title)
                        .onSubmit { rename(folder) }
                    TextField("Emoji", text: $emoji)
                        .onSubmit { setEmoji(folder) }
                    Picker("Tile shape", selection: Binding(get: { folder.shape }, set: { setShape($0) })) {
                        ForEach(Self.shapes, id: \.0) { shape in
                            Text(LocalizedStringKey(shape.1)).tag(shape.0)
                        }
                    }
                    Toggle(isOn: Binding(get: { folder.hideTitle }, set: { setHideTitle($0) })) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Hide title")
                            Text("Only show the cover image").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                } header: {
                    Text("Display")
                }
                .disabled(model.busy)
                Section {
                    ForEach(Array(folder.sources.enumerated()), id: \.offset) { _, source in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(verbatim: source.title)
                            Text(LocalizedStringKey(source.kind)).font(.caption).foregroundStyle(.secondary)
                        }
                        .focusable()
                        .contextMenu {
                            Button("Move up") { moveSource(source, by: -1) }
                            Button("Move down") { moveSource(source, by: 1) }
                            Button("Remove", role: .destructive) {
                                model.save { done in
                                    model.kit.removeSource(collectionId: collectionId, folderId: folderId, key: source.key, completion: done)
                                }
                            }
                        }
                    }
                    NavigationLink("Add catalog") { CatalogSourcePicker(model: model, collectionId: collectionId, folderId: folderId) }
                    NavigationLink("Add TMDB source") { TmdbSourcePicker(model: model, collectionId: collectionId, folderId: folderId) }
                } header: {
                    Text("Source")
                } footer: {
                    Text("Press and hold a source to move or remove it.")
                }
                if let error = model.error {
                    Text(verbatim: error).foregroundStyle(.red)
                }
            }
            .announced(model.error, count: model.failures)
            .navigationTitle("Edit folder")
            .onAppear {
                title = folder.title
                emoji = folder.emoji ?? ""
            }
        } else {
            MessageView(message: tr("This folder is no longer in your collections."))
        }
    }

    // Each field is saved on its own, so this doesn't undo another device's change to another.

    private func rename(_ folder: EditableFolder) {
        let title = title.trimmingCharacters(in: .whitespaces)
        guard !title.isEmpty, title != folder.title else { return }
        model.save { done in model.kit.renameFolder(collectionId: collectionId, folderId: folderId, title: title, completion: done) }
    }

    private func setEmoji(_ folder: EditableFolder) {
        let emoji = emoji.trimmingCharacters(in: .whitespaces)
        guard emoji != (folder.emoji ?? "") else { return }
        model.save { done in model.kit.setFolderEmoji(collectionId: collectionId, folderId: folderId, emoji: emoji, completion: done) }
    }

    private func setShape(_ shape: String) {
        model.save { done in model.kit.setFolderShape(collectionId: collectionId, folderId: folderId, shape: shape, completion: done) }
    }

    private func setHideTitle(_ hideTitle: Bool) {
        model.save { done in model.kit.setFolderHideTitle(collectionId: collectionId, folderId: folderId, hideTitle: hideTitle, completion: done) }
    }

    private func moveSource(_ source: EditableSource, by: Int) {
        let key = source.key
        model.save { done in
            model.kit.moveSource(collectionId: collectionId, folderId: folderId, key: key, by: Int32(by), completion: done)
        }
    }
}

/// The installed addons' catalogs, to add one to a folder.
private struct CatalogSourcePicker: View {
    @ObservedObject var model: CollectionsEditorModel
    let collectionId: String
    let folderId: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let choices = model.kit.catalogChoices()
        List {
            if choices.isEmpty {
                Text("Install an addon with catalogs to add one here.").foregroundStyle(.secondary)
            }
            ForEach(Array(choices.enumerated()), id: \.offset) { _, choice in
                Button {
                    model.save { done in
                        model.kit.addCatalogSource(collectionId: collectionId, folderId: folderId, choice: choice, completion: done)
                    }
                    dismiss()
                } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(verbatim: "\(choice.name) · \(tr(choice.typeLabel))")
                        Text(verbatim: choice.addonName).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
        .navigationTitle("Select catalogs")
    }
}

/// A TMDB movie collection, production company or person, found by name, to add to a folder.
private struct TmdbSourcePicker: View {
    @ObservedObject var model: CollectionsEditorModel
    let collectionId: String
    let folderId: String
    @Environment(\.dismiss) private var dismiss
    @State private var kind = "collection"
    @State private var query = ""
    @State private var hits: [TmdbSourceHit] = []
    @State private var searching = false
    @State private var error: String?
    /// Goes up with each search that found nothing or failed, so VoiceOver says the same words again.
    @State private var failures = 0
    /// Counts searches: only the latest one's answer is shown.
    @State private var searchCount = 0

    private static let kinds: [(String, String)] = [("collection", "TMDB collection"), ("company", "Production"), ("person", "Person")]

    var body: some View {
        List {
            Section {
                Picker("Source", selection: $kind) {
                    ForEach(Self.kinds, id: \.0) { kind in
                        Text(LocalizedStringKey(kind.1)).tag(kind.0)
                    }
                }
                TextField("Search", text: $query)
                    .onSubmit { Task { await search() } }
                if searching {
                    ProgressView()
                }
                if let error {
                    Text(verbatim: error).foregroundStyle(.red)
                }
            }
            Section {
                ForEach(hits, id: \.id) { hit in
                    Button {
                        model.save { done in model.kit.addTmdbSource(collectionId: collectionId, folderId: folderId, hit: hit, completion: done) }
                        dismiss()
                    } label: {
                        HStack(spacing: 20) {
                            RemoteImage(url: hit.image, placeholder: hit.name)
                                .frame(width: 60, height: 90)
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                            VStack(alignment: .leading, spacing: 6) {
                                Text(verbatim: hit.name)
                                if let subtitle = hit.subtitle {
                                    Text(verbatim: subtitle).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            }
        }
        .announced(error, count: failures)
        .navigationTitle("Add TMDB source")
        .onChange(of: kind) { _, _ in
            hits = []
            Task { await search() }
        }
    }

    private func search() async {
        let text = query.trimmingCharacters(in: .whitespaces)
        searchCount += 1
        let current = searchCount
        guard !text.isEmpty else {
            // Nothing to look for: a search still running is no longer shown.
            searching = false
            return
        }
        let kind = kind
        searching = true
        defer { if current == searchCount { searching = false } }
        do {
            let found = try await model.kit.searchTmdbSources(kind: kind, query: text)
            guard current == searchCount else { return }
            hits = found
            error = found.isEmpty ? tr("No results") : nil
            if found.isEmpty { failures += 1 }
        } catch is CancellationError {
        } catch {
            guard current == searchCount else { return }
            self.error = error.localizedDescription
            failures += 1
        }
    }
}
