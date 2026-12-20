import FetchShared
import SwiftUI

/// What the player shows about the title over the video: on the loading screen, the pause
/// overlay and for the content advisory. From the title page that opened it.
struct PlayerInfo {
    let title: String
    let logo: String?
    let backdrop: String?
    let overview: String?
    /// "2019", as the addon gives it.
    let year: String?
    /// The episode playing, for a show.
    let season: Int?
    let episode: Int?
    let episodeTitle: String?
    let cast: [String]
    /// The IMDb id the advisory is looked up by; nil when the title has none.
    let imdbId: String?

    init(meta: MetaDetail, videoId: String) {
        let playing = meta.seasons.flatMap(\.episodes).first { $0.id == videoId }
        title = meta.name
        logo = meta.logo
        backdrop = meta.background
        overview = playing?.overview?.isEmpty == false ? playing?.overview : meta.overview
        year = meta.releaseInfo
        season = playing.map { Int($0.season) }
        episode = playing.map { Int($0.episode) }
        episodeTitle = playing?.title
        cast = meta.cast.filter { $0.job == nil }.map(\.name)
        imdbId = meta.imdbId ?? (meta.id.hasPrefix("tt") ? String(meta.id.split(separator: ":").first ?? "") : nil)
    }

    /// Another live channel tuned from this one's player: only its name is known here, so no
    /// artwork, overview or cast of the channel the page was opened for.
    init(channel name: String) {
        title = name
        logo = nil
        backdrop = nil
        overview = nil
        year = nil
        season = nil
        episode = nil
        episodeTitle = nil
        cast = []
        imdbId = nil
    }

    /// "2019 · S1 E2": the year and, for a show, the episode.
    var details: String {
        var parts: [String] = []
        if let year, !year.isEmpty { parts.append(year) }
        if let season, let episode { parts.append("S\(season) E\(episode)") }
        return parts.joined(separator: " · ")
    }
}

/// The subtitle style this Apple TV keeps for itself while it isn't signed in to a website (the
/// profile's synced one otherwise).
enum DeviceSubtitleStyle {
    /// Also where the style's four choices were kept before it followed the profile; the kit reads both forms.
    private static let key = "mpvSubtitleStyle"

    static var encoded: String? { UserDefaults.standard.string(forKey: key) }

    static func save(_ style: SubtitleStyleSummary) {
        UserDefaults.standard.set(style.encoded(), forKey: key)
    }
}

/// The time of day and when the video ends at this speed, top right while the controls show
/// (the profile's "Clock", as on the Android TV).
struct PlayerClock: View {
    let position: Double
    let duration: Double
    let speed: Double

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(alignment: .trailing, spacing: 4) {
                Text(context.date, style: .time).font(.headline)
                if duration > 0 {
                    let left = max(duration - position, 0) / max(speed, 0.01)
                    Text(tr("Ends at %@", context.date.addingTimeInterval(left).formatted(date: .omitted, time: .shortened)))
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
            }
            .monospacedDigit()
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
        .background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 16))
    }
}

/// The title and its details over the paused video, a while after you pause (the profile's
/// "Pause overlay", as on the Android TV). Any button takes it away.
struct PauseInfoOverlay: View {
    let info: PlayerInfo
    let showClock: Bool

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            LinearGradient(colors: [.black.opacity(0.25), .black.opacity(0.85)], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()
            VStack(alignment: .leading, spacing: 14) {
                Text("You’re watching").font(.callout).foregroundStyle(.secondary)
                TitleLogo(info: info, height: 110)
                if !info.details.isEmpty {
                    Text(verbatim: info.details).font(.callout).foregroundStyle(.secondary)
                }
                if let episodeTitle = info.episodeTitle, !episodeTitle.isEmpty {
                    Text(verbatim: episodeTitle).font(.title3.bold()).lineLimit(2)
                }
                if let overview = info.overview, !overview.isEmpty {
                    Text(verbatim: overview).font(.callout).foregroundStyle(.secondary).lineLimit(3)
                        .frame(maxWidth: 1100, alignment: .leading)
                }
                if !info.cast.isEmpty {
                    Text("Cast").font(.caption.bold()).foregroundStyle(.secondary).padding(.top, 8)
                    Text(verbatim: info.cast.prefix(8).joined(separator: "   ")).font(.callout).lineLimit(1)
                }
            }
            .padding(80)
        }
        .overlay(alignment: .topTrailing) {
            if showClock {
                TimelineView(.everyMinute) { context in
                    Text(context.date, style: .time).font(.largeTitle).monospacedDigit()
                }
                .padding(80)
            }
        }
        .allowsHitTesting(false)
    }
}

/// The title's logo, or its name where it has none (or the logo doesn't load).
private struct TitleLogo: View {
    let info: PlayerInfo
    let height: CGFloat

    var body: some View {
        if let logo = info.logo, let url = URL(string: logo) {
            AsyncImage(url: url) { phase in
                if let image = phase.image {
                    image.resizable().aspectRatio(contentMode: .fit)
                } else if case .failure = phase {
                    name
                } else {
                    Color.clear
                }
            }
            .frame(maxWidth: 600, maxHeight: height, alignment: .leading)
        } else {
            name
        }
    }

    private var name: some View {
        Text(verbatim: info.title).font(.title.bold()).lineLimit(2)
    }
}

/// The content advisory as a video starts, top left for a few seconds (the profile's
/// "Parental guide", as on the Android TV).
struct ParentalGuideView: View {
    let lines: [ParentalLineSummary]

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            RoundedRectangle(cornerRadius: 2)
                .fill(Color.accentColor)
                .frame(width: 4, height: CGFloat(lines.count) * 38)
            VStack(alignment: .leading, spacing: 6) {
                ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                    HStack(spacing: 0) {
                        Text(tr(line.label)).bold()
                        Text(verbatim: " · ").foregroundStyle(.secondary)
                        Text(tr(line.severity)).foregroundStyle(.secondary)
                    }
                    .font(.callout)
                    .frame(height: 32)
                }
            }
        }
        .padding(60)
        .shadow(color: .black.opacity(0.6), radius: 6)
    }
}

/// Until the first frame: the title's backdrop and logo, with what the player is doing when the
/// profile shows it (the Android TV's loading overlay).
struct PlayerLoadingScreen: View {
    let info: PlayerInfo?
    let fallbackTitle: String
    /// "Starting stream…", or nil to show none.
    let status: String?

    var body: some View {
        ZStack {
            Color.black
            if let backdrop = info?.backdrop, let url = URL(string: backdrop) {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().aspectRatio(contentMode: .fill)
                    } else {
                        Color.black
                    }
                }
                .overlay(Color.black.opacity(0.55))
                .clipped()
            }
            VStack(spacing: 36) {
                if let info {
                    TitleLogo(info: info, height: 160)
                } else {
                    Text(verbatim: fallbackTitle).font(.title.bold()).lineLimit(2)
                }
                ProgressView()
                if let status {
                    Text(status).font(.callout).foregroundStyle(.secondary)
                }
            }
            .padding(80)
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
    }
}
