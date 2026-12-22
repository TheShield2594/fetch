import FetchShared
import SwiftUI

/// Settings › Layout › Hidden from Up Next: the shows removed from Continue Watching, each brought
/// back by selecting it, as the Android TV's list. They follow the profile through the website.
struct HiddenNextUpView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var shows: [HiddenNextUpSummary] = []

    var body: some View {
        List {
            if shows.isEmpty {
                Text("No shows are hidden from Up Next.").foregroundStyle(.secondary)
            } else {
                Section {
                    ForEach(shows, id: \.contentId) { show in
                        Button {
                            store.kit.restoreNextUp(contentId: show.contentId)
                            store.refreshProgress()
                            shows = store.kit.hiddenNextUp()
                        } label: {
                            HStack(spacing: 24) {
                                Text(verbatim: show.title)
                                Spacer()
                                Text("Restore").foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: {
                    Text("Select a show to bring it back to Up Next.")
                }
            }
        }
        .navigationTitle("Hidden from Up Next")
        .onAppear { shows = store.kit.hiddenNextUp() }
    }
}
