import AVFoundation
import FetchShared
import SwiftUI

/// Whether posters show their title and year under them: the profile's synced "Poster labels"
/// (`poster_labels_enabled`), set at the app's root.
private struct PosterLabelsKey: EnvironmentKey {
    static let defaultValue = true
}

extension EnvironmentValues {
    var posterLabels: Bool {
        get { self[PosterLabelsKey.self] }
        set { self[PosterLabelsKey.self] = newValue }
    }
}

/// How big posters are and how round: the profile's synced "Width" and "Corner radius"
/// (`poster_card_width_dp`, `poster_card_corner_radius_dp`), set at the app's root.
struct CardMetrics: Equatable {
    /// Against the usual size.
    var scale: CGFloat = 1
    /// The corners' radius; nil for tvOS's own card, until one is picked.
    var corners: CGFloat?

    static let usualWidth: CGFloat = 220
    /// A poster's width; its height is half as much again.
    var posterWidth: CGFloat { (Self.usualWidth * scale).rounded() }
    /// A landscape card's.
    var landscapeWidth: CGFloat { (380 * scale).rounded() }

    init() {}

    init(_ layout: LayoutSummary) {
        scale = CGFloat(layout.cardScale)
        if layout.cardCorners >= 0 { corners = CGFloat(layout.cardCorners) * Self.usualWidth }
    }

    /// A page's grid of posters: as many as fit across, six at the usual size.
    var gridColumns: [GridItem] {
        let spacing: CGFloat = 48
        let across: CGFloat = 6 * Self.usualWidth + 5 * spacing
        let count = max(Int((across + spacing) / (posterWidth + spacing)), 1)
        return Array(repeating: GridItem(.fixed(posterWidth), spacing: spacing), count: count)
    }
}

private struct CardMetricsKey: EnvironmentKey {
    static let defaultValue = CardMetrics()
}

extension EnvironmentValues {
    var cardMetrics: CardMetrics {
        get { self[CardMetricsKey.self] }
        set { self[CardMetricsKey.self] = newValue }
    }
}

/// A poster's button: tvOS's card, whose corners are its own, or with corners picked in Settings a
/// plain button whose picture ([cardPicture]) has them and takes the focus effect itself.
private struct PosterButton: ViewModifier {
    @Environment(\.cardMetrics) private var metrics

    func body(content: Content) -> some View {
        if let corners = metrics.corners {
            content.buttonStyle(.borderless).buttonBorderShape(.roundedRectangle(radius: corners))
        } else {
            content.buttonStyle(.card)
        }
    }
}

private struct CardPicture: ViewModifier {
    @Environment(\.cardMetrics) private var metrics

    func body(content: Content) -> some View {
        if let corners = metrics.corners {
            content.clipShape(RoundedRectangle(cornerRadius: corners)).hoverEffect(.highlight)
        } else {
            content
        }
    }
}

extension View {
    /// For a button (or link) whose label is a [cardPicture].
    func posterButton() -> some View { modifier(PosterButton()) }

    /// The picture on a [posterButton].
    func cardPicture() -> some View { modifier(CardPicture()) }
}

/// One line at the usual text size, two at a larger one, where one would cut more of the text off.
private struct LabelLines: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize

    func body(content: Content) -> some View {
        content.lineLimit(typeSize > .xLarge ? 2 : 1)
    }
}

/// Text that takes focus only so the remote can scroll to it, with a ring while it has it: tvOS
/// draws nothing of its own on a plain `focusable()`.
private struct FocusableText: ViewModifier {
    let cornerRadius: CGFloat
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        content
            .focusable()
            .focused($focused)
            .overlay {
                // Outside the text's own edge, so a chip's colour never touches the ring.
                RoundedRectangle(cornerRadius: cornerRadius + 6)
                    .stroke(.white, lineWidth: 4)
                    .padding(-6)
                    .opacity(focused ? 1 : 0)
            }
    }
}

extension View {
    func labelLines() -> some View { modifier(LabelLines()) }

    /// Use this, not a bare `focusable()`, on text that only shows something.
    func focusableText(cornerRadius: CGFloat = 8) -> some View { modifier(FocusableText(cornerRadius: cornerRadius)) }
}

/// A movie's full release date in the Apple TV's language ("15 March 2024"), from an addon's
/// `released` (yyyy-MM-dd, maybe with a time), as the Android TV shows it with "Full release
/// date" on; nil when it can't be read.
enum ReleaseDate {
    private static let parser: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter
    }()

    private static let display: DateFormatter = {
        let formatter = DateFormatter()
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.setLocalizedDateFormatFromTemplate("dMMMMy")
        return formatter
    }()

    static func full(_ raw: String?) -> String? {
        guard let raw, raw.count >= 10, let date = parser.date(from: String(raw.prefix(10))) else { return nil }
        return display.string(from: date)
    }

    /// A Next Up episode's air date as the Android TV's card says it: "Airs Today", "Airs
    /// Tomorrow", else "Airs" and the date. Days count in the Apple TV's own time zone.
    static func airs(_ raw: String?) -> String? {
        guard let raw, raw.count >= 10 else { return nil }
        let local = DateFormatter()
        local.locale = Locale(identifier: "en_US_POSIX")
        local.dateFormat = "yyyy-MM-dd"
        guard let date = local.date(from: String(raw.prefix(10))) else { return nil }
        let calendar = Calendar.current
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: Date()), to: calendar.startOfDay(for: date)).day ?? 0
        if days == 0 { return tr("Airs Today") }
        if days == 1 { return tr("Airs Tomorrow") }
        let short = DateFormatter()
        short.setLocalizedDateFormatFromTemplate("dMMM")
        return tr("Airs %@", short.string(from: date))
    }
}

/// What VoiceOver reads after a card's title: what the card shows besides it. A card's own label
/// hides everything inside the button, and the lines under it never take focus.
enum CardSpeech {
    static func value(_ caption: String?, shuffle: Bool = false, ready: Bool = false) -> String {
        var parts = (caption ?? "").components(separatedBy: " · ").filter { !$0.isEmpty }
        // A shuffled Next Up's caption says it already.
        if shuffle && !parts.contains(tr("Shuffle")) { parts.append(tr("Shuffle")) }
        if ready { parts.append(tr("Ready tonight")) }
        return parts.joined(separator: ", ")
    }
}

/// A focusable poster with its title under it, in tvOS's card style.
struct PosterCard: View {
    let name: String
    let poster: String?
    /// The addon's poster, for when [poster] (the profile's custom poster service's) doesn't load.
    var fallback: String? = nil
    var caption: String? = nil
    var progress: Double? = nil
    /// Its width, when not the profile's.
    var fixedWidth: CGFloat? = nil
    /// Its Best match starts at once: a dot in the corner, as on the Android TV.
    var ready = false
    /// The show shuffles: a shuffle badge in the corner, as on the Android TV.
    var shuffle = false
    /// Called when the card takes focus: Home's hero shows its title.
    var onFocus: (() -> Void)? = nil
    /// Called when the card loses focus: Home's hero trailer stops.
    var onBlur: (() -> Void)? = nil
    let action: () -> Void
    @FocusState private var focused: Bool
    @Environment(\.posterLabels) private var labels
    @Environment(\.cardMetrics) private var metrics

    private var width: CGFloat { fixedWidth ?? metrics.posterWidth }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(action: action) {
                ZStack(alignment: .bottom) {
                    RemoteImage(url: poster, placeholder: name, fallback: fallback)
                        .frame(width: width, height: width * 1.5)
                        .clipped()
                    if let progress, progress > 0 {
                        ProgressView(value: progress)
                            .tint(.red)
                            .padding(10)
                    }
                }
                .overlay(alignment: .topLeading) {
                    if shuffle {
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
                .cardPicture()
            }
            .posterButton()
            .accessibilityLabel(name)
            .accessibilityValue(CardSpeech.value(caption, shuffle: shuffle, ready: ready))
            .focused($focused)
            .onChange(of: focused) { _, now in
                if now { onFocus?() } else { onBlur?() }
            }
            if labels {
                Text(name)
                    .font(.caption)
                    .labelLines()
                    .frame(width: width, alignment: .leading)
                if let caption {
                    Text(caption)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .labelLines()
                        .frame(width: width, alignment: .leading)
                }
            }
        }
    }
}

/// An image from an addon, with the title written in while it loads or when there is none.
/// [fallback]: another image to try when [url] fails (the addon's poster behind a custom one).
struct RemoteImage: View {
    let url: String?
    let placeholder: String
    var fallback: String? = nil

    var body: some View {
        AsyncImage(url: url.flatMap(URL.init(string:))) { phase in
            if let image = phase.image {
                image.resizable().aspectRatio(contentMode: .fill)
            } else if case .failure = phase, let fallback, fallback != url {
                RemoteImage(url: fallback, placeholder: placeholder)
            } else {
                ZStack {
                    Color.white.opacity(0.08)
                    Text(placeholder)
                        .font(.caption)
                        .multilineTextAlignment(.center)
                        .padding(8)
                }
            }
        }
    }
}

/// A focusable landscape card for Home's catalog rows, with "Landscape posters" on (the Android
/// TV's `modern_landscape_posters_enabled`): the addon's landscape art, else the backdrop with
/// the title's logo over it, else the poster. With [alwaysLogo] ("Always show the logo"), the
/// backdrop and logo even when the addon has landscape art.
struct LandscapeCard: View {
    let meta: MetaSummary
    var alwaysLogo = false
    var caption: String? = nil
    /// The card's trailer, over its picture once it plays (the Android TV's `EXPANDED_CARD`).
    var trailer: AVPlayer? = nil
    var onFocus: (() -> Void)? = nil
    var onBlur: (() -> Void)? = nil
    let action: () -> Void
    @FocusState private var focused: Bool
    @Environment(\.posterLabels) private var labels
    @Environment(\.cardMetrics) private var metrics

    private var width: CGFloat { metrics.landscapeWidth }

    private var art: (url: String?, logo: Bool) {
        if !alwaysLogo, let landscape = meta.landscapePoster { return (landscape, false) }
        if let background = meta.background { return (background, meta.logo != nil) }
        return (meta.poster, false)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button(action: action) {
                RemoteImage(url: art.url, placeholder: art.logo ? "" : meta.name, fallback: meta.posterFallback)
                    .frame(width: width, height: width * 9 / 16)
                    .clipped()
                    .overlay(alignment: .bottomLeading) {
                        if art.logo, let logo = meta.logo {
                            ZStack(alignment: .bottomLeading) {
                                LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom)
                                AsyncImage(url: URL(string: logo)) { phase in
                                    if let image = phase.image {
                                        image.resizable().aspectRatio(contentMode: .fit)
                                    } else {
                                        Text(verbatim: meta.name).font(.caption.bold()).lineLimit(2)
                                    }
                                }
                                .frame(maxWidth: width * 0.55, maxHeight: width * 0.16, alignment: .bottomLeading)
                                .padding(14)
                            }
                        }
                    }
                    .overlay {
                        if let trailer {
                            TrailerVideoLayer(player: trailer)
                                .frame(width: width, height: width * 9 / 16)
                                .clipped()
                                .transition(.opacity)
                        }
                    }
                    .animation(.easeInOut(duration: 0.4), value: trailer != nil)
                    .cardPicture()
            }
            .posterButton()
            .accessibilityLabel(meta.name)
            .accessibilityValue(CardSpeech.value(caption))
            .focused($focused)
            .onChange(of: focused) { _, now in
                if now { onFocus?() } else { onBlur?() }
            }
            if labels {
                Text(verbatim: meta.name)
                    .font(.caption)
                    .labelLines()
                    .frame(width: width, alignment: .leading)
                if let caption {
                    Text(verbatim: caption)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .labelLines()
                        .frame(width: width, alignment: .leading)
                }
            }
        }
    }
}

/// A titled horizontal row of posters, as on the Android TV home screen. [title] is shown as
/// given: a catalog's or the profile's own name stays as it is; pass the app's own through `tr`.
struct PosterRow<Item, Card: View>: View {
    let title: String
    let items: [Item]
    /// A line under the title saying what the row is (Ready tonight's explainer).
    var subtitle: String? = nil
    let card: (Item) -> Card

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            VStack(alignment: .leading, spacing: 6) {
                Text(verbatim: title).font(.headline)
                if let subtitle {
                    Text(verbatim: subtitle).font(.caption).foregroundStyle(.secondary)
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 40) {
                    ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                        card(item)
                    }
                }
                .padding(.vertical, 24)
            }
        }
    }
}

/// A message in place of content, with an optional retry. VoiceOver announces it.
struct MessageView: View {
    let message: String
    var retry: (() -> Void)? = nil

    var body: some View {
        VStack(spacing: 20) {
            Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            if let retry {
                Button("Try again", action: retry)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(60)
        .announced(tr(message))
    }
}
