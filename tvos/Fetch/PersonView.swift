import FetchShared
import SwiftUI

/// A cast page, as on the Android TV: the person's photo and biography from TMDB, then their
/// movies and shows, most popular first. Needs the profile's TMDB key from the website.
struct PersonView: View {
    let tmdbId: Int
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var person: PersonSummary?
    @State private var error: String?

    var body: some View {
        ScrollView {
            if let person {
                VStack(alignment: .leading, spacing: 40) {
                    HStack(alignment: .top, spacing: 48) {
                        RemoteImage(url: person.photo, placeholder: person.name)
                            .frame(width: 300, height: 450)
                            .clipped()
                        VStack(alignment: .leading, spacing: 24) {
                            Text(verbatim: person.name).font(.largeTitle.bold())
                            if let biography = person.biography {
                                Text(verbatim: biography).lineLimit(12).frame(maxWidth: 1100, alignment: .leading)
                            }
                        }
                    }
                    credits(tr("Movies"), person.credits.filter { $0.type == "movie" })
                    credits(tr("TV shows"), person.credits.filter { $0.type != "movie" })
                }
                .padding(60)
            } else if let error {
                MessageView(message: error) { Task { await load() } }
            } else {
                ProgressView().frame(maxWidth: .infinity).padding(80)
            }
        }
        .navigationTitle(name)
        .task { await load() }
    }

    @ViewBuilder
    private func credits(_ title: String, _ items: [MetaSummary]) -> some View {
        if !items.isEmpty {
            PosterRow(title: title, items: items) { item in
                VStack(alignment: .leading, spacing: 10) {
                    NavigationLink(value: Route.detail(type: item.type, id: item.id, name: item.name)) {
                        PosterLabel(name: item.name, poster: item.poster)
                    }
                    .buttonStyle(.card)
                    Text(item.name).font(.caption).lineLimit(1).frame(width: 220, alignment: .leading)
                }
            }
        }
    }

    private func load() async {
        error = nil
        do {
            person = try await store.kit.loadPerson(tmdbId: tmdbId, name: name)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
