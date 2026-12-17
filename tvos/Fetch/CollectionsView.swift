import FetchShared
import SwiftUI

/// A collection on Home, as on the Android TV: a titled row of its folders' tiles.
struct CollectionRow: View {
    let collection: CollectionSummary

    var body: some View {
        PosterRow(title: collection.title, items: collection.folders) { folder in
            NavigationLink(value: Route.folder(folder)) {
                FolderTile(folder: folder)
            }
            .buttonStyle(.borderless)
        }
    }
}

/// A folder's tile: its cover, else its emoji, else its name, in the folder's shape.
private struct FolderTile: View {
    let folder: FolderSummary

    private var size: CGSize {
        switch folder.shape {
        case "poster": return CGSize(width: 220, height: 330)
        case "landscape": return CGSize(width: 400, height: 225)
        default: return CGSize(width: 260, height: 260)
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ZStack {
                if folder.cover != nil {
                    RemoteImage(url: folder.cover, placeholder: folder.title)
                } else {
                    Color.white.opacity(0.08)
                    Text(verbatim: folder.emoji ?? folder.title)
                        .font(folder.emoji != nil ? .system(size: 96) : .headline)
                        .multilineTextAlignment(.center)
                        .padding(12)
                }
            }
            .frame(width: size.width, height: size.height)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .hoverEffect(.highlight)
            if !folder.hideTitle {
                Text(verbatim: folder.title)
                    .font(.caption)
                    .lineLimit(1)
                    .frame(width: size.width, alignment: .leading)
            }
        }
        .accessibilityLabel(folder.title)
    }
}

/// A folder's titles, a tab for each source (and "All" for them together), as on the Android TV.
struct FolderView: View {
    let folder: FolderSummary

    @EnvironmentObject private var store: AddonStore
    @State private var tabs: [FolderTabSummary] = []
    @State private var tab: Int32 = 0
    @State private var titles: [MetaSummary] = []
    @State private var page: Int32 = 0
    @State private var hasMore = true
    @State private var loading = false
    @State private var error: String?

    private let columns = Array(repeating: GridItem(.fixed(220), spacing: 48), count: 6)

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 40) {
                if tabs.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 24) {
                            ForEach(tabs, id: \.index) { item in
                                Button {
                                    tab = item.index
                                } label: {
                                    Text(verbatim: item.index < 0 ? tr("All") : item.label)
                                        .fontWeight(item.index == tab ? .bold : .regular)
                                }
                            }
                        }
                        .padding(.vertical, 20)
                    }
                }
                LazyVGrid(columns: columns, spacing: 56) {
                    ForEach(Array(titles.enumerated()), id: \.offset) { index, title in
                        NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                            PosterLabel(name: title.name, poster: title.poster)
                        }
                        .buttonStyle(.card)
                        .onAppear {
                            if index >= titles.count - 6 { Task { await loadMore() } }
                        }
                    }
                }
                if loading {
                    ProgressView().frame(maxWidth: .infinity).padding()
                } else if let error {
                    MessageView(message: error) { Task { await loadMore() } }
                } else if titles.isEmpty && !hasMore {
                    MessageView(message: "No items available")
                }
            }
            .padding(.horizontal, 64)
        }
        .navigationTitle(folder.title)
        .onAppear {
            if tabs.isEmpty {
                tabs = store.kit.folderTabs(collectionId: folder.collectionId, folderId: folder.id)
                tab = tabs.first?.index ?? 0
            }
        }
        .task(id: tab) {
            titles = []
            page = 0
            hasMore = true
            await loadMore()
        }
    }

    private func loadMore() async {
        guard !loading, hasMore else { return }
        loading = true
        error = nil
        defer { loading = false }
        let current = tab
        do {
            let next = try await store.kit.loadFolderPage(folder, tab: current, page: page + 1)
            guard current == tab else { return }
            let known = Set(titles.map(\.id))
            let fresh = next.items.filter { !known.contains($0.id) }
            titles.append(contentsOf: fresh)
            page += 1
            hasMore = next.hasMore && !fresh.isEmpty
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
