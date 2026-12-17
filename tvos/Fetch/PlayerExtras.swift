import FetchShared
import SwiftUI

/// The sleep timer, as on the Android TV app: a number of minutes, or to the end of what's
/// playing. It lives outside the player so it carries on into the next episode, and it runs on
/// the uptime clock so a clock or time-zone change can't move it. Used on the main thread only.
final class SleepTimer: ObservableObject {
    static let shared = SleepTimer()

    enum Choice: Hashable {
        case minutes(Int)
        case endOfTitle

        var label: String {
            switch self {
            case .minutes(let minutes): return tr("%@ minutes", String(minutes))
            case .endOfTitle: return tr("End of this title")
            }
        }
    }

    /// The list after "Off": 15, 30, 45, 60, 90 minutes, then the end of the title.
    static let choices: [Choice] = [.minutes(15), .minutes(30), .minutes(45), .minutes(60), .minutes(90), .endOfTitle]

    @Published private(set) var choice: Choice?
    private var endsAt: TimeInterval?

    private static var now: TimeInterval { ProcessInfo.processInfo.systemUptime }

    func set(_ choice: Choice?) {
        self.choice = choice
        if case .minutes(let minutes) = choice {
            endsAt = Self.now + Double(minutes) * 60
        } else {
            endsAt = nil
        }
    }

    var stopsAtEndOfTitle: Bool { choice == .endOfTitle }

    /// A minutes timer that has run out.
    var hasExpired: Bool { endsAt.map { Self.now >= $0 } ?? false }

    /// A timer that ran out while nothing played doesn't stop the next title at once.
    func clearIfExpired() {
        if hasExpired { set(nil) }
    }

    /// "Sleep in 12 min", "Sleep at the end", or nil while off.
    var status: String? {
        switch choice {
        case nil: return nil
        case .endOfTitle: return tr("Sleep at the end")
        case .minutes:
            // Rounded up, so it never reads 0 while running.
            let left = max((endsAt ?? Self.now) - Self.now, 0)
            return tr("Sleep in %@ min", String(Int((left / 60).rounded(.up))))
        }
    }
}

/// One playback's skip segments, Up Next card and next-episode autoplay, for either engine: the
/// player reports where it is ([update]) and shows what this says. The rules are the shared ones
/// the Android TV and desktop apps use, with the profile's settings synced from the website.
@MainActor
final class PlayerExtrasModel: ObservableObject {
    struct SkipButton: Equatable {
        let label: String
        let target: Double
    }

    @Published private(set) var skipButton: SkipButton?
    /// "Skipped intro", for a moment after an automatic skip.
    @Published private(set) var note: String?
    /// The Up Next card, with the episode it's for.
    @Published private(set) var upNext: EpisodeSummary?
    /// Seconds left before the next episode starts, while the countdown runs.
    @Published private(set) var countdown: Int?
    /// Seconds left before the player closes, while "Are you still watching?" asks.
    @Published private(set) var stillWatching: Int?

    /// The addons' subtitles for this video, the profile's languages first.
    @Published private(set) var addonSubtitles: [AddonSubtitleSummary] = []
    /// Every addon has answered (or given up).
    @Published private(set) var addonSubtitlesLoaded = false
    /// The profile's subtitle languages and when subtitles turn on.
    let subtitles: SubtitleSession

    let next: EpisodeSummary?
    private let autoPlay: Bool
    /// Autoplay is on but this many episodes in a row ask first (see `FetchKit.mayAutoplay`).
    private let asksStillWatching: Bool
    private var stillWatchingTask: Task<Void, Never>?
    private let countdownSeconds: Int
    private var session: PlaybackExtrasSession?
    private var noteTask: Task<Void, Never>?

    private var buttonStart: Double?
    private var buttonShownAt = Date.distantPast
    private var buttonHideMs = 0
    private var buttonDismissed = false
    private var upNextDismissed = false
    /// Seconds played since the countdown began: playing time only, so a pause holds it and a
    /// seek doesn't count.
    private var countdownPlayed: Double?
    private var lastPosition: Double?
    private var advancing = false

    /// Set by the player: go to a position.
    var seek: (Double) -> Void = { _ in }
    /// Set by whoever opened the player: start [next]; the Bool is true when it started on its
    /// own (the countdown ran out, or the episode ended), not from a button press.
    var playNext: (EpisodeSummary, Bool) -> Void = { _, _ in }
    /// Set by whoever opened the player: close it (the sleep timer ran out).
    var close: () -> Void = {}

    /// [mayAutoplay] false asks "Are you still watching?" when this episode ends instead of
    /// going on (the synced count of episodes in a row, or a kids profile's cap, was reached).
    init(kit: FetchKit, contentId: String, videoId: String, mayAutoplay: Bool = true) {
        let settings = kit.playerExtras()
        next = kit.nextEpisode(contentId: contentId, videoId: videoId)
        autoPlay = settings.autoPlayNextEpisode && mayAutoplay
        asksStillWatching = settings.autoPlayNextEpisode && !mayAutoplay
        countdownSeconds = Int(settings.countdownSeconds)
        subtitles = kit.subtitleSession(deviceLanguage: Self.deviceLanguage)
        SleepTimer.shared.clearIfExpired()
        Task { [weak self] in
            let session = try? await kit.playbackExtras(contentId: contentId, videoId: videoId)
            self?.session = session
        }
        let subtitleSession = subtitles
        Task { [weak self] in
            let found = (try? await kit.loadAddonSubtitles(contentId: contentId, videoId: videoId, session: subtitleSession)) ?? []
            self?.addonSubtitles = found
            self?.addonSubtitlesLoaded = true
        }
        // The sleep timer is checked by the clock, so it also runs out while paused.
        Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self else { return }
                if !self.advancing, SleepTimer.shared.hasExpired {
                    SleepTimer.shared.set(nil)
                    self.close()
                    return
                }
            }
        }
    }

    /// This Apple TV's language, for the profile's "Same as the TV" ("pt-BR" kept apart from "pt",
    /// as the website's list does).
    private static var deviceLanguage: String {
        let locale = Locale(identifier: Locale.preferredLanguages.first ?? "en")
        let code = locale.language.languageCode?.identifier ?? "en"
        if code == "pt", locale.region?.identifier == "BR" { return "pt-BR" }
        return code
    }

    /// Where playback is, every time it moves. [controlsVisible]: the player's controls are up,
    /// which brings back a Skip button that was dismissed or hid itself.
    func update(position: Double, duration: Double, controlsVisible: Bool) {
        guard !advancing, position.isFinite, duration.isFinite else { return }
        if SleepTimer.shared.hasExpired {
            SleepTimer.shared.set(nil)
            close()
            return
        }
        // Forward movement small enough to be playback, not a seek.
        let played = lastPosition.map { position - $0 }.flatMap { $0 > 0 && $0 <= 2 ? $0 : nil } ?? 0
        lastPosition = position
        guard let session else { return }
        let moment = session.at(positionSec: position, durationSec: duration)
        if moment.autoSkip {
            seek(moment.autoSkipTarget)
            show(note: moment.autoSkipNote)
        }
        updateUpNext(moment, played: played)
        updateSkipButton(moment, controlsVisible: controlsVisible)
    }

    private func updateSkipButton(_ moment: PlaybackMoment, controlsVisible: Bool) {
        // The Up Next card takes the place of Skip Ending.
        guard moment.hasButton, upNext == nil else {
            if !moment.hasButton { buttonStart = nil }
            skipButton = nil
            return
        }
        if buttonStart != moment.buttonStart {
            buttonStart = moment.buttonStart
            buttonShownAt = Date()
            buttonHideMs = Int(moment.buttonAutoHideMs)
            buttonDismissed = false
        }
        let autoHidden = Date().timeIntervalSince(buttonShownAt) * 1000 > Double(buttonHideMs)
        let visible = (!buttonDismissed || controlsVisible) && (!autoHidden || controlsVisible)
        let button = SkipButton(label: moment.buttonLabel, target: moment.buttonTarget)
        if skipButton != (visible ? button : nil) { skipButton = visible ? button : nil }
    }

    private func updateUpNext(_ moment: PlaybackMoment, played: Double) {
        // As on the Android TV, the episode plays out and the question comes at its end.
        guard moment.upNext, let next, !upNextDismissed, !asksStillWatching else {
            // Seeking back before the card's time brings it back next time round.
            if !moment.upNext { upNextDismissed = false }
            if upNext != nil { upNext = nil }
            countdownPlayed = nil
            if countdown != nil { countdown = nil }
            return
        }
        if upNext == nil { upNext = next }
        guard autoPlay, moment.countdownMayStart, !SleepTimer.shared.stopsAtEndOfTitle else {
            countdownPlayed = nil
            if countdown != nil { countdown = nil }
            return
        }
        let total = countdownPlayed.map { $0 + played } ?? 0
        countdownPlayed = total
        let left = max(Int((Double(countdownSeconds) - total).rounded(.up)), 0)
        if countdown != left { countdown = left }
        if left == 0 { playNextNow(automatic: true) }
    }

    func skip() {
        guard let skipButton else { return }
        seek(skipButton.target)
        buttonDismissed = true
        self.skipButton = nil
    }

    func dismissSkip() {
        buttonDismissed = true
        skipButton = nil
    }

    func playNextNow(automatic: Bool = false) {
        guard let next, !advancing else { return }
        advancing = true
        playNext(next, automatic)
    }

    func dismissUpNext() {
        upNextDismissed = true
        upNext = nil
        countdown = nil
        countdownPlayed = nil
    }

    /// The file played to its end. True when the next episode starts; false when the player should close.
    func ended() -> Bool {
        if SleepTimer.shared.stopsAtEndOfTitle {
            SleepTimer.shared.set(nil)
            return false
        }
        if next != nil, asksStillWatching {
            askStillWatching()
            return true
        }
        guard next != nil, autoPlay, !upNextDismissed else { return false }
        playNextNow(automatic: true)
        return true
    }

    /// How long "Are you still watching?" waits before closing the player, as on the Android TV.
    static let stillWatchingSeconds = 60

    private func askStillWatching() {
        guard stillWatchingTask == nil else { return }
        stillWatching = Self.stillWatchingSeconds
        // Counted against a deadline, not by adding up sleeps, which can run late.
        let deadline = Date().addingTimeInterval(TimeInterval(Self.stillWatchingSeconds))
        stillWatchingTask = Task { [weak self] in
            while !Task.isCancelled {
                let left = deadline.timeIntervalSinceNow
                if left <= 0 { break }
                let wait = left - left.rounded(.down)
                try? await Task.sleep(nanoseconds: UInt64((wait > 0 ? wait : 1) * 1_000_000_000))
                guard !Task.isCancelled, let self else { return }
                let shown = max(Int(deadline.timeIntervalSinceNow.rounded(.up)), 0)
                if self.stillWatching != shown { self.stillWatching = shown }
            }
            guard !Task.isCancelled else { return }
            self?.stopWatching()
        }
    }

    /// "Are you still watching?" was answered yes: the next episode starts, as a button press.
    func keepWatching() {
        guard stillWatching != nil else { return }
        stillWatchingTask?.cancel()
        stillWatching = nil
        playNextNow(automatic: false)
    }

    /// "Are you still watching?" was answered no, or went unanswered: the player closes.
    func stopWatching() {
        guard stillWatching != nil else { return }
        stillWatchingTask?.cancel()
        stillWatching = nil
        close()
    }

    private func show(note text: String) {
        guard !text.isEmpty else { return }
        note = text
        noteTask?.cancel()
        noteTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            self?.note = nil
        }
    }
}

/// The Skip button, as the mpv player draws it: Select presses it, Menu puts it away.
struct SkipButtonView: View {
    let button: PlayerExtrasModel.SkipButton

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: "forward.end.fill")
            Text(tr(button.label)).bold()
        }
        .padding(.horizontal, 32)
        .padding(.vertical, 18)
        .background(.regularMaterial, in: Capsule())
        .overlay(alignment: .bottom) {
            Text("Select to skip").font(.caption2).foregroundStyle(.secondary).offset(y: 34)
        }
    }
}

/// "Are you still watching?", as the mpv player draws it: Select plays the next episode, Menu
/// closes the player, and it closes by itself when the countdown runs out.
struct StillWatchingCard: View {
    let episode: EpisodeSummary
    let secondsLeft: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Are you still watching?").font(.title2.bold())
            Text("S\(episode.season) E\(episode.episode) · \(episode.title)").font(.headline).lineLimit(2)
            Text(tr("Stopping in %@", String(secondsLeft))).font(.callout).foregroundStyle(.secondary).monospacedDigit()
            Text("Select to play · Menu to stop").font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: 620, alignment: .leading)
        .padding(32)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 24))
    }
}

/// The Up Next card: the next episode, and the countdown to it when autoplay is on.
struct UpNextCard: View {
    let episode: EpisodeSummary
    let countdown: Int?

    var body: some View {
        HStack(spacing: 24) {
            AsyncImage(url: episode.thumbnail.flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(16 / 9, contentMode: .fill)
            } placeholder: {
                Color.white.opacity(0.1)
            }
            .frame(width: 240, height: 135)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            VStack(alignment: .leading, spacing: 8) {
                Text(countdown.map { tr("Next episode in %@", String($0)) } ?? tr("Up Next")).font(.headline).foregroundStyle(.secondary)
                Text("S\(episode.season) E\(episode.episode) · \(episode.title)").font(.title3.bold()).lineLimit(2)
                Text("Select to play now · Menu to keep watching").font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: 520, alignment: .leading)
        }
        .padding(28)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 24))
    }
}
