import UIKit

/// Players Fetch can hand a source to, through their URL schemes (#1544, item 1), for anyone
/// who prefers them, or for a source Fetch's own players can't open.
///
/// Each scheme must be listed in Info.plist's LSApplicationQueriesSchemes (project.yml), or
/// `canOpenURL` reports the app as missing.
///
/// Fetch can't tell how far you got in another player, so playback there doesn't update
/// Continue Watching.
enum ExternalPlayer: String, CaseIterable, Identifiable {
    case infuse
    case vlc

    var id: String { rawValue }

    var name: String {
        switch self {
        case .infuse: return "Infuse"
        case .vlc: return "VLC"
        }
    }

    /// The scheme `canOpenURL` checks.
    var scheme: String {
        switch self {
        case .infuse: return "infuse"
        case .vlc: return "vlc-x-callback"
        }
    }

    /// The link that opens [stream] in this player, or nil when [stream] isn't an address.
    /// Infuse's `play` action documents `sub` (a subtitle file's address) and `position` (whole
    /// seconds to start from), so [subtitle] and [startSeconds] go to it. VLC's x-callback
    /// `stream` action documents only `url` (and the callbacks), so VLC gets neither.
    func link(for stream: String, subtitle: String? = nil, startSeconds: Double = 0) -> URL? {
        guard URL(string: stream) != nil, let encoded = Self.encodeComponent(stream) else { return nil }
        switch self {
        case .infuse:
            var link = "infuse://x-callback-url/play?url=\(encoded)"
            if let subtitle, URL(string: subtitle) != nil, let sub = Self.encodeComponent(subtitle) {
                link += "&sub=\(sub)"
            }
            if startSeconds.isFinite, startSeconds >= 1 {
                link += "&position=\(Int(startSeconds))"
            }
            return URL(string: link)
        case .vlc:
            return URL(string: "vlc-x-callback://x-callback-url/stream?url=\(encoded)")
        }
    }

    /// This player takes a subtitle and a start position ([link]).
    var takesSubtitleAndPosition: Bool { self == .infuse }

    /// Whether the player is installed on this Apple TV.
    @MainActor
    var isInstalled: Bool {
        guard let probe = URL(string: "\(scheme)://") else { return false }
        return UIApplication.shared.canOpenURL(probe)
    }

    /// The installed players, in this order.
    @MainActor
    static var installed: [ExternalPlayer] { allCases.filter(\.isInstalled) }

    /// Opens [stream] in this player. Returns false when it couldn't.
    @MainActor
    func open(_ stream: String, subtitle: String? = nil, startSeconds: Double = 0) async -> Bool {
        guard let url = link(for: stream, subtitle: subtitle, startSeconds: startSeconds) else { return false }
        return await UIApplication.shared.open(url)
    }

    /// Percent-encodes [value] for use as one query value: everything but RFC 3986's unreserved
    /// characters, so a link's own `?`, `&`, `=` and `+` reach the player intact.
    static func encodeComponent(_ value: String) -> String? {
        value.addingPercentEncoding(withAllowedCharacters: unreserved)
    }

    /// RFC 3986's unreserved characters, ASCII only (`.alphanumerics` would let other
    /// scripts' letters through unencoded).
    private static let unreserved = CharacterSet(
        charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    )
}
