import FetchShared
import SwiftUI

/// A cast page, as on the Android TV: the person's photo, when and where they were born (and
/// died), their age and biography from TMDB, then Known for (their best-known titles), their
/// movies and their shows (released newest first, each with their role). For someone known for
/// directing or writing, or opened from a title's crew ([credits] "crew"), the rows are their
/// work behind the camera. Needs the profile's TMDB key from the website.
struct PersonView: View {
    let tmdbId: Int
    let name: String
    /// "crew" for their work behind the camera first, "cast" for their acting, "auto" by what they are known for.
    var credits: String = "auto"

    @EnvironmentObject private var store: AddonStore
    @Environment(\.cardMetrics) private var metrics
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
                        VStack(alignment: .leading, spacing: 16) {
                            Text(verbatim: person.name).font(.largeTitle.bold())
                            if let born = bornLine(person) {
                                Text(verbatim: born).foregroundStyle(.secondary)
                            }
                            if let place = person.placeOfBirth {
                                Text(verbatim: place).foregroundStyle(.secondary)
                            }
                            if let biography = person.biography {
                                Text(verbatim: biography).lineLimit(12).frame(maxWidth: 1100, alignment: .leading)
                                    .padding(.top, 8)
                            }
                        }
                    }
                    row(tr("Known for"), person.knownFor)
                    row(tr("Movies"), person.movies.isEmpty && person.shows.isEmpty ? person.credits.filter { $0.type == "movie" } : person.movies)
                    row(tr("TV shows"), person.movies.isEmpty && person.shows.isEmpty ? person.credits.filter { $0.type != "movie" } : person.shows)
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

    /// "Born: 2 May 1970 (age 56)", or "Born: 2 May 1970 — †1 May 2020 (age 49)", as the Android TV writes it.
    private func bornLine(_ person: PersonSummary) -> String? {
        guard let birthday = person.birthday else { return nil }
        let born = Self.display(birthday)
        var line: String
        if let deathday = person.deathday {
            line = tr("Born: %@ — †%@", born, Self.display(deathday))
        } else {
            line = tr("Born: %@", born)
        }
        if person.age >= 0 {
            line += " (" + tr("age %@", String(person.age)) + ")"
        }
        return line
    }

    private static let parser: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    private static let formatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate("dMMMy")
        return formatter
    }()

    /// A TMDB date ("1970-05-02") in the viewer's own way of writing dates; as it came when it isn't one.
    private static func display(_ date: String) -> String {
        guard let parsed = parser.date(from: String(date.prefix(10))) else { return date }
        return formatter.string(from: parsed)
    }

    @ViewBuilder
    private func row(_ title: String, _ items: [MetaSummary]) -> some View {
        if !items.isEmpty {
            PosterRow(title: title, items: items) { item in
                VStack(alignment: .leading, spacing: 10) {
                    NavigationLink(value: Route.detail(type: item.type, id: item.id, name: item.name)) {
                        PosterLabel(name: item.name, poster: item.poster)
                    }
                    .posterButton()
                    .accessibilityValue(CardSpeech.value(item.releaseInfo))
                    Text(item.name).font(.caption).lineLimit(1).frame(width: metrics.posterWidth, alignment: .leading)
                    if let caption = item.releaseInfo, !caption.isEmpty {
                        Text(verbatim: caption).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            .frame(width: metrics.posterWidth, alignment: .leading)
                    }
                }
            }
        }
    }

    private func load() async {
        error = nil
        do {
            person = try await store.kit.loadPerson(tmdbId: tmdbId, name: name, credits: credits)
        } catch is CancellationError {
            return
        } catch {
            self.error = error.localizedDescription
        }
    }
}
