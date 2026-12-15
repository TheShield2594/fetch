import Foundation

/// Where a chosen source plays (Addons › Playback): ask each time, Fetch's own player, or
/// one of the external players. Stored in UserDefaults under [key].
enum SourcePlayerChoice: Hashable {
    case ask
    case fetch
    case external(ExternalPlayer)

    static let key = "sourcePlayer"

    init?(rawValue: String) {
        switch rawValue {
        case "ask": self = .ask
        case "fetch": self = .fetch
        default:
            guard let player = ExternalPlayer(rawValue: rawValue) else { return nil }
            self = .external(player)
        }
    }

    var rawValue: String {
        switch self {
        case .ask: return "ask"
        case .fetch: return "fetch"
        case .external(let player): return player.rawValue
        }
    }

    var label: String {
        switch self {
        case .ask: return "Ask each time"
        case .fetch: return "Fetch"
        case .external(let player): return player.name
        }
    }

    static var all: [SourcePlayerChoice] {
        [.ask, .fetch] + ExternalPlayer.allCases.map { .external($0) }
    }

    /// Whether [link] looks like something AVPlayer can't open: an MKV, AVI or WebM file. A
    /// guess from the address; a debrid link without an extension still gets tried.
    static func looksUnplayable(_ link: String) -> Bool {
        let path = (URL(string: link)?.path ?? link).lowercased()
        return [".mkv", ".avi", ".webm"].contains { path.hasSuffix($0) }
    }
}
