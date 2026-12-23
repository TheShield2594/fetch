import FetchShared
import SwiftUI

/// A Continue Watching card in the profile's style (the Android TV's
/// `continue_watching_card_style`): a landscape card (CARD, the default), a poster strip with the
/// title and progress beside it (WIDE), or a poster (POSTER). A card shows the episode's still
/// when the profile uses them (not on a poster), blurred for a Next Up episode when the profile
/// blurs them, as the Android TV's `continueWatchingImageModel` and `continueWatchingShouldBlur`.
struct ContinueWatchingCard: View {
    let item: ProgressSummary
    let layout: LayoutSummary
    /// What the card says under (or beside) the title: the episode and time left, Shuffle, or when it airs.
    let caption: String
    var ready = false
    var onFocus: (() -> Void)? = nil
    var onBlur: (() -> Void)? = nil
    let action: () -> Void
    @FocusState private var focused: Bool
    @Environment(\.posterLabels) private var labels
    @Environment(\.cardMetrics) private var metrics

    private var landscapeWidth: CGFloat { metrics.landscapeWidth }
    /// The wide card keeps its height on a small size, which its lines need.
    private var wideScale: CGFloat { max(metrics.scale, 1) }
    private var wideWidth: CGFloat { 380 * wideScale }
    private var wideHeight: CGFloat { 214 * wideScale }

    var body: some View {
        switch layout.continueWatchingCardStyle {
        case ContinueWatchingCardStyles.shared.POSTER:
            PosterCard(name: item.name, poster: item.poster, fallback: item.posterFallback, caption: caption,
                       progress: progress, ready: ready, shuffle: item.shuffle,
                       onFocus: onFocus, onBlur: onBlur, action: action)
        case ContinueWatchingCardStyles.shared.WIDE:
            wide
        default:
            landscape
        }
    }

    private var progress: Double? { item.upNext ? nil : item.fraction }

    /// The still when it shows: an aired episode's (a Next Up not out yet shows the show's art first).
    private var still: String? {
        guard layout.episodeThumbnails, let thumbnail = item.thumbnail else { return nil }
        return item.upcoming ? nil : thumbnail
    }

    /// The landscape card's picture: the still, else the backdrop, else the poster.
    private var landscapeArt: String? { still ?? item.background ?? item.poster }

    /// The wide card's strip, which prefers poster art: the still, else the poster, else the backdrop.
    private var stripArt: String? { still ?? item.poster ?? item.background }

    /// Blurred only when the picture is a Next Up episode's own still.
    private var blurred: Bool { layout.blurNextUp && item.upNext && still != nil }

    private var landscape: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(action: action) {
                art(landscapeArt, width: landscapeWidth, height: landscapeWidth * 9 / 16, showsLogo: still == nil)
                    .cardPicture()
            }
            .posterButton()
            .accessibilityLabel(item.name)
            .accessibilityValue(CardSpeech.value(caption, shuffle: item.shuffle, ready: ready))
            .focused($focused)
            .onChange(of: focused) { _, now in
                if now { onFocus?() } else { onBlur?() }
            }
            if labels {
                Text(verbatim: item.name).font(.caption).lineLimit(1)
                    .frame(width: landscapeWidth, alignment: .leading)
                Text(verbatim: caption).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    .frame(width: landscapeWidth, alignment: .leading)
            }
        }
    }

    private var wide: some View {
        Button(action: action) {
            HStack(alignment: .top, spacing: 0) {
                art(stripArt, width: wideHeight * 2 / 3, height: wideHeight, showsLogo: false)
                VStack(alignment: .leading, spacing: 8) {
                    Text(verbatim: item.name).font(.headline).lineLimit(2)
                    Text(verbatim: caption).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                    if let episodeTitle = item.episodeTitle {
                        Text(verbatim: episodeTitle).font(.caption).lineLimit(2)
                    }
                }
                .padding(16)
                .frame(width: wideWidth - wideHeight * 2 / 3, height: wideHeight, alignment: .topLeading)
            }
            .background(Color.white.opacity(0.06))
            .cardPicture()
        }
        .posterButton()
        .accessibilityLabel(item.name)
        .accessibilityValue(CardSpeech.value([caption, item.episodeTitle].compactMap { $0 }.joined(separator: " · "),
                                             shuffle: item.shuffle, ready: ready))
        .focused($focused)
        .onChange(of: focused) { _, now in
            if now { onFocus?() } else { onBlur?() }
        }
    }

    /// The picture with the progress bar, the ready dot and the shuffle badge over it; the
    /// title's logo over a backdrop when there's one.
    private func art(_ url: String?, width: CGFloat, height: CGFloat, showsLogo: Bool) -> some View {
        ZStack(alignment: .bottom) {
            RemoteImage(url: url, placeholder: item.name, fallback: url == item.poster ? item.posterFallback : nil)
                .frame(width: width, height: height)
                .blur(radius: blurred ? 24 : 0)
                .clipped()
            if showsLogo, url == item.background, let logo = item.logo {
                AsyncImage(url: URL(string: logo)) { phase in
                    if let image = phase.image { image.resizable().aspectRatio(contentMode: .fit) }
                }
                .frame(maxWidth: width * 0.55, maxHeight: height * 0.3)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(14)
            }
            if let progress, progress > 0 {
                ProgressView(value: progress)
                    .tint(.red)
                    .padding(10)
            }
        }
        .frame(width: width, height: height)
        .overlay(alignment: .topLeading) {
            if item.shuffle {
                Image(systemName: "shuffle")
                    .font(.caption.bold())
                    .padding(8)
                    .background(.black.opacity(0.6), in: Circle())
                    .padding(10)
            }
        }
        .overlay(alignment: .topTrailing) {
            if ready {
                Circle()
                    .fill(.green)
                    .frame(width: 18, height: 18)
                    .overlay(Circle().stroke(.black.opacity(0.6), lineWidth: 2))
                    .padding(12)
            }
        }
    }
}
