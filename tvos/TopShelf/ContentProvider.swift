import Foundation
import TVServices

/// The Top Shelf for Fetch: the open profile's Continue Watching, as the app last wrote it to
/// the App Group (Fetch/TopShelfFeed.swift; the same shape is decoded here). Selecting an item
/// opens its page; Play starts it where it was stopped.
final class ContentProvider: TVTopShelfContentProvider {
    private struct Feed: Decodable {
        var title: String
        var items: [Item]
    }

    private struct Item: Decodable {
        var id: String
        var name: String
        var image: String?
        var wide: Bool
        var progress: Double
        var open: String
        var play: String
    }

    override func loadTopShelfContent(completionHandler: @escaping (TVTopShelfContent?) -> Void) {
        completionHandler(content())
    }

    private func content() -> TVTopShelfContent? {
        let group = (Bundle.main.object(forInfoDictionaryKey: "FetchAppGroup") as? String) ?? ""
        guard !group.isEmpty, let defaults = UserDefaults(suiteName: group),
              let data = defaults.data(forKey: "topShelf.continueWatching"),
              let feed = try? JSONDecoder().decode(Feed.self, from: data),
              !feed.items.isEmpty else { return nil }
        let items: [TVTopShelfSectionedItem] = feed.items.map { entry in
            let item = TVTopShelfSectionedItem(identifier: entry.id)
            item.title = entry.name
            item.imageShape = entry.wide ? .hdtv : .poster
            if let image = entry.image.flatMap(URL.init(string:)) {
                item.setImageURL(image, for: [.screenScale1x, .screenScale2x])
            }
            if entry.progress > 0 { item.playbackProgress = min(entry.progress, 1) }
            if let open = URL(string: entry.open) { item.displayAction = TVTopShelfAction(url: open) }
            if let play = URL(string: entry.play) { item.playAction = TVTopShelfAction(url: play) }
            return item
        }
        let section = TVTopShelfItemCollection(items: items)
        section.title = feed.title
        return TVTopShelfSectionedContent(sections: [section])
    }
}
