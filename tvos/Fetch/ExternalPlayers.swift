import UIKit

/// Players Fetch can hand a source to, through their URL schemes (#1544, item 1). They play
/// what AVPlayer can't, such as MKV, until Fetch has its own player for those (#1543).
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
    func link(for stream: String) -> URL? {
        guard URL(string: stream) != nil, let encoded = Self.encodeComponent(stream) else { return nil }
        switch self {
        case .infuse:
            return URL(string: "infuse://x-callback-url/play?url=\(encoded)")
        case .vlc:
            return URL(string: "vlc-x-callback://x-callback-url/stream?url=\(encoded)")
        }
    }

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
    func open(_ stream: String) async -> Bool {
        guard let url = link(for: stream) else { return false }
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
