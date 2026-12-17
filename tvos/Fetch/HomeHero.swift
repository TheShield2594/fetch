import FetchShared
import SwiftUI

/// What Home's hero shows: the focused title, as on the Android TV.
struct HeroTitle: Equatable {
    let type: String
    let id: String
    var name: String
    var background: String?
    var logo: String?
    var description: String?
    /// "2019 · 2h 12m · Drama · IMDb 7.8", or where Continue Watching is.
    var facts: String

    var key: String { "\(type):\(id)" }
    /// Missing art, logo or plot the title's page can fill in.
    var incomplete: Bool { background == nil || logo == nil || description == nil }

    init(_ meta: MetaSummary) {
        type = meta.type
        id = meta.id
        name = meta.name
        background = meta.background
        logo = meta.logo
        description = meta.overview
        facts = Self.facts(releaseInfo: meta.releaseInfo, runtime: meta.runtime, genres: meta.genres, imdbRating: meta.imdbRating)
    }

    init(_ item: ProgressSummary) {
        type = item.contentType
        id = item.contentId
        name = item.name
        background = item.background
        logo = nil
        description = nil
        facts = item.shuffle && item.upNext ? tr("Shuffle") : item.label
    }

    /// The page's details, keeping what the card already had.
    mutating func fill(from meta: MetaDetail) {
        background = background ?? meta.background
        logo = logo ?? meta.logo
        description = description ?? meta.overview
        if facts.isEmpty {
            facts = Self.facts(releaseInfo: meta.releaseInfo, runtime: meta.runtime, genres: meta.genres, imdbRating: meta.imdbRating)
        }
    }

    static func facts(releaseInfo: String?, runtime: String?, genres: [String], imdbRating: String?) -> String {
        var parts: [String] = []
        if let releaseInfo { parts.append(releaseInfo) }
        if let runtime { parts.append(runtime) }
        parts.append(contentsOf: genres.prefix(2))
        if let imdbRating { parts.append("IMDb \(imdbRating)") }
        return parts.joined(separator: " · ")
    }
}

/// The focused title's backdrop behind Home, full screen and darkened toward the rows.
struct HeroBackdrop: View {
    let title: HeroTitle?

    var body: some View {
        // Overlays, so the picture (filling, not fitting) never sizes the screen.
        Color.black
            .overlay {
                if let background = title?.background {
                    RemoteImage(url: background, placeholder: "")
                        .id(background)
                        .transition(.opacity)
                }
            }
            .overlay {
                LinearGradient(colors: [.black.opacity(0.15), .black.opacity(0.75), .black.opacity(0.95)], startPoint: .top, endPoint: .bottom)
            }
            .overlay {
                LinearGradient(colors: [.black.opacity(0.8), .clear], startPoint: .leading, endPoint: .trailing)
            }
            .clipped()
            .animation(.easeInOut(duration: 0.4), value: title?.background)
            .ignoresSafeArea()
    }
}

/// The hero's words over the backdrop: logo or name, facts and a two-line plot.
struct HeroText: View {
    let title: HeroTitle

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let logo = title.logo {
                AsyncImage(url: URL(string: logo)) { phase in
                    if let image = phase.image {
                        image.resizable().aspectRatio(contentMode: .fit)
                    } else {
                        Text(verbatim: title.name).font(.title2.bold())
                    }
                }
                .frame(maxWidth: 560, maxHeight: 150, alignment: .leading)
            } else {
                Text(verbatim: title.name).font(.title2.bold()).lineLimit(2)
            }
            if !title.facts.isEmpty {
                Text(verbatim: title.facts).font(.callout).foregroundStyle(.secondary)
            }
            if let description = title.description {
                Text(verbatim: description)
                    .font(.callout)
                    .lineLimit(2)
                    .frame(maxWidth: 1000, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 300, alignment: .bottomLeading)
        .id(title.key)
        .transition(.opacity)
    }
}

/// The Spotlight row: wide cards first on Home while Continue Watching is empty. While focus
/// rests on it untouched, it moves on to the next card every ten seconds, as on the Android TV.
struct SpotlightRow: View {
    let titles: [MetaSummary]
    /// How long a card keeps focus before the row moves on.
    let advanceMs: Int64
    let focus: (MetaSummary) -> Void
    let open: (MetaSummary) -> Void
    @FocusState private var focused: Int?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text(tr("Spotlight")).font(.headline)
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 40) {
                        ForEach(Array(titles.enumerated()), id: \.offset) { index, meta in
                            card(meta, index: index)
                                .id(index)
                        }
                    }
                    .padding(.vertical, 24)
                }
                .onChange(of: focused) { _, index in
                    guard let index, titles.indices.contains(index) else { return }
                    withAnimation { proxy.scrollTo(index) }
                }
                // The focused card's title, also when the row changes under a resting focus.
                .onChange(of: focusedTitle) { _, title in
                    if let title { focus(title) }
                }
            }
        }
        // Each move, by the remote or by itself, starts the wait again.
        .task(id: focused) {
            guard let index = focused, !reduceMotion, titles.count > 1 else { return }
            try? await Task.sleep(nanoseconds: UInt64(advanceMs) * 1_000_000)
            guard !Task.isCancelled, focused == index else { return }
            focused = (index + 1) % titles.count
        }
    }

    private var focusedTitle: MetaSummary? {
        guard let index = focused, titles.indices.contains(index) else { return nil }
        return titles[index]
    }

    private func card(_ meta: MetaSummary, index: Int) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button { open(meta) } label: {
                RemoteImage(url: meta.background ?? meta.poster, placeholder: meta.name)
                    .frame(width: 480, height: 270)
                    .clipped()
            }
            .buttonStyle(.card)
            .accessibilityLabel(meta.name)
            .focused($focused, equals: index)
            Text(verbatim: meta.name)
                .font(.caption)
                .lineLimit(1)
                .frame(width: 480, alignment: .leading)
        }
    }
}
