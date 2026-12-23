import FetchShared
import Foundation

/// The volume boost, as the Android TV's "Amplification (PCM)": 0 to 10 dB through a limiter, in
/// both players. It lasts for what you're watching, Up Next included, unless "Persist between
/// sessions" keeps it. This Apple TV's own, as it is each Android TV's.
enum AudioBoost {
    static let maxDb = Int(NightModeDynamics.shared.MAX_BOOST_DB)
    private static let savedKey = "player.audioBoostDb"
    private static let persistKey = "player.audioBoostPersists"

    /// What is playing now is boosted by this much; 0 is off.
    private(set) static var db = saved

    static var persists: Bool {
        get { UserDefaults.standard.bool(forKey: persistKey) }
        set {
            UserDefaults.standard.set(newValue, forKey: persistKey)
            if newValue { UserDefaults.standard.set(db, forKey: savedKey) }
        }
    }

    private static var saved: Int {
        persists ? min(max(UserDefaults.standard.integer(forKey: savedKey), 0), maxDb) : 0
    }

    static func set(_ value: Int) {
        db = min(max(value, 0), maxDb)
        if persists { UserDefaults.standard.set(db, forKey: savedKey) }
    }

    /// Something new is opened to watch: the boost kept, or none.
    static func begin() { db = saved }

    static func label(_ db: Int) -> String { tr("%@ dB", String(db)) }
}
