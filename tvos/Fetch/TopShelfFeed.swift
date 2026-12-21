import FetchShared
import Foundation
import TVServices

/// Continue Watching for the Top Shelf (the optional FetchTopShelf extension, `topshelf.yml`):
/// the open profile's cards, written to the App Group the extension reads, and the links its
/// items open. Without the extension (the default IPA) the app has no App Group and writes nothing.
enum TopShelfFeed {
    /// The App Group, from Info.plist; blank in a build without Top Shelf.
    static let appGroup: String? = {
        let group = (Bundle.main.object(forInfoDictionaryKey: "FetchAppGroup") as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
        return group.isEmpty || group.hasPrefix("$") ? nil : group
    }()

    /// The key the extension reads (TopShelf/ContentProvider.swift).
    static let key = "topShelf.continueWatching"
    static let scheme = "fetchtv"
    /// As many as the Top Shelf row shows without scrolling far.
    private static let limit = 12

    struct Feed: Codable, Equatable {
        var title: String
        var items: [Item]
    }

    struct Item: Codable, Equatable {
        var id: String
        var name: String
        var image: String?
        /// The picture is a backdrop (16:9) rather than a poster.
        var wide: Bool
        var progress: Double
        var open: String
        var play: String
    }

    private static var lastWritten: Feed?

    /// Writes `cards` for the extension and asks tvOS to read them again, when they changed.
    @MainActor
    static func publish(_ cards: [ProgressSummary]) {
        guard let group = appGroup, let defaults = UserDefaults(suiteName: group) else { return }
        let feed = Feed(title: tr("Continue Watching"), items: cards.prefix(limit).map(item))
        guard feed != lastWritten else { return }
        lastWritten = feed
        guard let data = try? JSONEncoder().encode(feed) else { return }
        defaults.set(data, forKey: key)
        TVTopShelfContentProvider.topShelfContentDidChange()
    }

    private static func item(_ card: ProgressSummary) -> Item {
        let wide = card.background != nil
        let label = card.upNext || card.season > 0 ? "\(card.name) · \(card.label)" : card.name
        // As Home's card: a shuffle without Home's pick, or an episode not out yet, opens the page.
        let playsAtOnce = !(card.upcoming || (card.shuffle && card.upNext && !card.shufflePick))
        let open = link("detail", card, video: nil)
        return Item(
            id: "\(card.contentId)|\(card.videoId)",
            name: label,
            image: card.background ?? card.poster,
            wide: wide,
            progress: card.fraction,
            open: open,
            play: playsAtOnce ? link("play", card, video: card.videoId) : open
        )
    }

    private static func link(_ action: String, _ card: ProgressSummary, video: String?) -> String {
        var parts = URLComponents()
        parts.scheme = scheme
        parts.host = action
        parts.queryItems = [
            URLQueryItem(name: "type", value: card.contentType),
            URLQueryItem(name: "id", value: card.contentId),
            URLQueryItem(name: "name", value: card.name),
        ] + (video.map { [URLQueryItem(name: "video", value: $0)] } ?? [])
        return parts.url?.absoluteString ?? ""
    }

    /// Where a Top Shelf link leads: the title's page, or the page starting the video.
    static func route(for url: URL) -> Route? {
        guard url.scheme == scheme, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        func value(_ name: String) -> String? { parts.queryItems?.first { $0.name == name }?.value?.nilIfBlank }
        guard let type = value("type"), let id = value("id") else { return nil }
        let name = value("name") ?? ""
        switch parts.host {
        case "play":
            guard let video = value("video") else { return .detail(type: type, id: id, name: name) }
            return .playVideo(type: type, id: id, name: name, videoId: video)
        case "detail":
            return .detail(type: type, id: id, name: name)
        default:
            return nil
        }
    }
}

private extension String {
    var nilIfBlank: String? { trimmingCharacters(in: .whitespaces).isEmpty ? nil : self }
}
