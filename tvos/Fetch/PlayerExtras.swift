import AVKit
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
            case .minutes(let minutes): return trCount("%ld minutes", minutes)
            case .endOfTitle: return tr("End of this title")
            }
        }
    }

    /// The list after "Off": 15, 30, 45, 60, 90 minutes, then the end of the title.
    static let choices: [Choice] = [.minutes(15), .minutes(30), .minutes(45), .minutes(60), .minutes(90), .endOfTitle]

    /// The Android TV's "Custom…" lengths: every 5 minutes up to four hours.
    static let customMinutes = Array(stride(from: 5, through: 240, by: 5))

    @Published private(set) var choice: Choice?

    /// A length from "Custom…", not one of [choices].
    var isCustom: Bool {
        guard let choice, case .minutes = choice else { return false }
        return !Self.choices.contains(choice)
    }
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

/// One video's sources, asked of every addon once and kept as they answer: for the next episode,
/// asked before the one playing ends, and for another source after one fails. Whoever needs them
/// reads [updates], which starts with the answers already in.
@MainActor
final class SourcePreload {
    let videoId: String
    private(set) var answers: [AddonStreams] = []
    /// Every addon has answered (or given up).
    private(set) var finished = false
    private var listeners: [(([AddonStreams], Bool) -> Void)] = []

    init(kit: FetchKit, type: String, videoId: String) {
        self.videoId = videoId
        Task { [weak self] in
            for await answer in kit.sources(type: type, videoId: videoId) {
                guard let self else { return }
                self.answers.append(answer)
                self.tell()
            }
            self?.finished = true
            self?.tell()
        }
    }

    private func tell() {
        for listener in listeners { listener(answers, finished) }
        if finished { listeners = [] }
    }

    /// The answers so far, then again each time another addon answers, until all have.
    func updates() -> AsyncStream<[AddonStreams]> {
        let (stream, continuation) = AsyncStream.makeStream(of: [AddonStreams].self)
        continuation.yield(answers)
        if finished {
            continuation.finish()
        } else {
            listeners.append { answers, finished in
                continuation.yield(answers)
                if finished { continuation.finish() }
            }
        }
        return stream
    }
}

/// One playback's skip segments, Up Next card, next-episode autoplay and the recommendation that
/// ends a movie, for either engine: the player reports where it is ([update]) and shows what this says. The rules are the shared ones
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
    /// What to watch next, for a movie or a show's last aired episode: looked up as the end nears.
    @Published private(set) var recommendations: [PostPlaySummary] = []
    /// The recommendation card shows over the player.
    @Published private(set) var recommending = false

    /// The addons' subtitles for this video, the profile's languages first.
    @Published private(set) var addonSubtitles: [AddonSubtitleSummary] = []
    /// Every addon has answered (or given up).
    @Published private(set) var addonSubtitlesLoaded = false
    /// The profile's subtitle languages and when subtitles turn on.
    let subtitles: SubtitleSession
    /// What the player shows over the video, and the subtitle style: the profile's synced
    /// player settings (clock, pause overlay, advisory, loading screen, skip silence, resolution cap).
    let display: PlayerDisplaySummary
    /// How far Left and Right skip, how long the controls stay up, and the audio languages: the
    /// profile's synced player settings, as on the Android TV.
    let controls: PlayerControlsSummary
    /// The title's original language from TMDB, for "Original language" audio, once looked up.
    private var originalLanguage: String?
    /// The audio languages to start on, best first; empty keeps the file's default track.
    var audioLanguages: [String] {
        controls.audioLanguages(deviceLanguages: Self.deviceLanguages, originalLanguage: originalLanguage)
    }
    /// The title playing, for the loading screen, the pause overlay and the advisory; set by
    /// whoever opened the player.
    var info: PlayerInfo?
    /// The content advisory, once looked up ([loadParentalGuide]).
    @Published private(set) var parentalLines: [ParentalLineSummary] = []
    private var parentalGuideAsked = false

    /// The Skip button's marker can be reported as wrong (an AniSkip one): its id, while playback
    /// is inside it, as the Android TV's long press on the button.
    @Published private(set) var reportableMarker: String?
    /// The Mark button shows: this Apple TV has an IntroDB API key and the title an IMDb id.
    let marking: SkipMarkingSummary?
    /// Where the Mark button recorded a segment's start; nil until it's pressed.
    @Published private(set) var markStart: Double?
    /// Set by Apple's player, which draws no notes: say how a marker report or submission went.
    var announce: ((String) -> Void)?
    /// Video quality for an HLS stream in Apple's player (mpv has none): the heights its master
    /// playlist offers, highest first, and the one chosen (0 is Auto), as the Android TV's picker.
    @Published private(set) var qualityOptions: [Int] = []
    @Published private(set) var qualityChoice = 0
    /// Set by Apple's player: hold the picture under this height; 0 is no limit.
    var applyMaxHeight: (Int) -> Void = { _ in }
    /// Apple's player's aspect mode ([AspectModes]), chosen in its transport bar; mpv keeps its own.
    @Published private(set) var aspectMode = "ORIGINAL"
    /// Set by Apple's player: show the video in this aspect mode.
    var applyAspect: (String) -> Void = { _ in }
    /// Apple's player can do every aspect mode: false leaves only Fit, Crop and Stretch.
    var aspectZooms = true

    func chooseAspect(_ mode: String) {
        aspectMode = mode
        applyAspect(mode)
    }

    /// Apple's player is behind the edge of a live stream's window: "Go live" shows.
    @Published var behindLive = false
    /// Set by Apple's player: back to the live edge.
    var goLive: () -> Void = {}

    /// "Prefer this next time?": what to offer after a source was picked from the list over Best
    /// match's choice, a few seconds into playback and for 12 seconds, as on the Android TV.
    @Published private(set) var preferSuggestions: [PreferenceSuggestionSummary]?
    /// Seconds played before the prompt is asked for; nil once it was.
    private var preferPlayed: Double? = 0
    private var preferTask: Task<Void, Never>?
    /// Markers reported from this playback: not offered again.
    private var reportedMarkers: Set<String> = []
    /// Reports sent and not answered yet: not offered again meanwhile, and offered again if they fail.
    private var reportingMarkers: Set<String> = []

    let next: EpisodeSummary?
    private let autoPlay: Bool
    /// Autoplay is on but this many episodes in a row ask first (see `FetchKit.mayAutoplay`).
    private let asksStillWatching: Bool
    private var stillWatchingTask: Task<Void, Never>?
    private let countdownSeconds: Int
    private var session: PlaybackExtrasSession?
    /// The skip services' session; [session] is it, or it with the chapters' skippable parts.
    private var providerSession: PlaybackExtrasSession?
    /// The file's chapters (mpv's), named parts of which stand in when the skip services know nothing.
    private var chapters: [MPVChapter] = []
    /// The length the chapter parts were last worked out for; 0 to work them out again.
    private var chapterDuration: Double = 0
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
    private let kit: FetchKit

    /// The lines of an addon subtitle file, for the player's Sync Line.
    func subtitleLines(url: String) async throws -> [SubtitleLineSummary] {
        try await kit.subtitleLines(url: url)
    }

    /// Auto Sync for the addon subtitle at `url`, with the others the addons offer to fall back on.
    func autoSync(url: String, thorough: Bool, toleranceMs: Int) async throws -> AutoSyncSession {
        try await kit.autoSync(url: url, offered: addonSubtitles, thorough: thorough, toleranceMs: toleranceMs)
    }

    private let contentId: String
    private var recommendationsAsked = false
    /// Menu put the card away: it doesn't come back, nor show at the end (as on the Android TV).
    private var recommendationsDismissed = false

    /// Set by the player: go to a position.
    var seek: (Double) -> Void = { _ in }
    /// Set by Apple's player, which draws no notes: say that a queue change didn't save.
    var queueSaveFailed: () -> Void = {}
    /// Set by whoever opened the player: start [next]; the Bool is true when it started on its
    /// own (the countdown ran out, or the episode ended), not from a button press.
    var playNext: (EpisodeSummary, Bool) -> Void = { _, _ in }
    /// Set by whoever opened the player: close it (the sleep timer ran out).
    var close: () -> Void = {}
    /// Set by whoever opened the player: close it and show these recommendations in its place.
    var recommend: ([PostPlaySummary]) -> Void = { _ in }
    /// Set by whoever opened the player: this source didn't open ([started] false) or stopped
    /// mid-way ([started] true). True when another source is being tried in its place; [manual]
    /// is the error screen's "Choose another source", else it's the player's own failure.
    /// Nil where there's nothing else to try. A Live TV channel is opened again, then its next
    /// source is tried, then the channel before comes back.
    var recoverFromFailure: ((_ started: Bool, _ manual: Bool) -> Bool)?
    /// Set by whoever opened the player: play this source of the same video from this position
    /// (in seconds), chosen in the player's Sources panel; nil before playback had a position,
    /// so the resume point the player opened with still applies.
    var switchSource: (StreamSummary, Double?) -> Void = { _, _ in }
    /// Playback of the loaded title has moved on (a zero after this is a real position).
    private var positioned = false
    /// Playback has moved on: a failure now is mid-way, not a source that wouldn't open.
    var hasPlayed: Bool { positioned }

    /// The show's seasons, for the player's Episodes panel; empty for a movie.
    var seasons: [SeasonSummary] = []

    /// An episode's name in the player's Episodes menu: "Episode N" for one not watched yet with
    /// the profile's spoiler blur on, as on the Android TV's episode panel.
    func episodeName(_ episode: EpisodeSummary) -> String {
        if kit.layoutSettings().blurUnwatchedEpisodes && !episode.watched { return tr("Episode") + " \(episode.episode)" }
        return "\(episode.episode). \(episode.title)"
    }
    /// The video playing (a movie's id, or the episode's).
    let videoId: String
    /// The playing video's sources, best first, for the Sources panel: asked for when it first opens.
    @Published private(set) var sources: [RankedSource] = []
    /// Every addon has answered.
    @Published private(set) var sourcesLoaded = false
    /// How each addon answered, in the order asked: the Android TV's status chips, which also
    /// filter the list to one addon.
    @Published private(set) var sourceStatuses: [SourceStatusSummary] = []
    /// The sources that gave nothing to play, or haven't answered yet, with why ("timed out").
    var sourceNotes: [SourceStatusSummary] { sourceStatuses.filter(\.isNoted) }
    /// The addon the Sources panel shows alone; nil shows all (the Android TV's addon filter).
    @Published var sourceFilter: String?
    /// The sources the panel lists: all, or the chosen addon's.
    var shownSources: [RankedSource] {
        guard let filter = sourceFilter else { return sources }
        return sources.filter { $0.source.addonName == filter }
    }
    /// The chips' addons: the ones asked, then any other that gave sources (a media server).
    var sourceAddons: [String] {
        var names = sourceStatuses.map(\.name)
        for ranked in sources where !names.contains(ranked.source.addonName) {
            names.append(ranked.source.addonName)
        }
        return names
    }
    private var sourcesAsked = false
    /// A Live TV channel: its sources aren't asked for again while it plays, as a media server
    /// would open another live stream (a second tuner) for the list.
    var isLive = false
    /// Moves a playing channel that many channels on in the guide's list (-1 is the one before); nil when it can't.
    var zap: ((Int) -> Void)?
    /// Live TV: the channels to change to, the one playing first and then those after it, wrapping round.
    var channels: [LiveChannelSummary] = []
    /// The numbers they show, by channel key ([FetchKit.liveChannelNumbers]).
    var channelNumbers: [String: String] = [:]
    /// The channel watched before this one; nil when there is none.
    var lastChannel: LiveChannelSummary?
    /// Changes to a channel from the player; nil when it can't.
    var tuneTo: ((LiveChannelSummary) -> Void)?
    /// Set for a Live TV channel: it shows a picture. A live stream has no length, so the start
    /// the players report for a title (with where it is of how long) may never come.
    var liveStarted: (() -> Void)?
    /// Set for a Live TV channel: its stream ended, which a channel never does; it is opened again.
    var liveEnded: (() -> Void)?
    /// Said as the player opens, in Apple's player too, which draws no notes: why the channel before is back.
    var openingAlert: String?

    /// A channel as the player's lists name it: its number, then its name.
    func channelLabel(_ channel: LiveChannelSummary) -> String {
        guard let number = channelNumbers[channel.key], number != channel.name else { return channel.name }
        return "\(number) · \(channel.name)"
    }
    private var sourcesTask: Task<Void, Never>?
    private let type: String
    /// The next episode's sources, asked for before this one ends (the profile's "Preload next
    /// episode"), so the next one starts sooner, as on the Android TV.
    private var preload: SourcePreload?

    /// [mayAutoplay] false asks "Are you still watching?" when this episode ends instead of
    /// going on (the synced count of episodes in a row, or a kids profile's cap, was reached).
    init(kit: FetchKit, type: String, contentId: String, videoId: String, mayAutoplay: Bool = true) {
        let settings = kit.playerExtras()
        self.kit = kit
        self.type = type
        self.contentId = contentId
        self.videoId = videoId
        next = kit.nextEpisode(contentId: contentId, videoId: videoId)
        autoPlay = settings.autoPlayNextEpisode && mayAutoplay
        asksStillWatching = settings.autoPlayNextEpisode && !mayAutoplay
        countdownSeconds = Int(settings.countdownSeconds)
        subtitles = kit.subtitleSession(deviceLanguage: Self.deviceLanguage)
        display = kit.playerDisplay(deviceSubtitleStyle: DeviceSubtitleStyle.encoded)
        controls = kit.playerControls()
        marking = kit.skipMarking(contentId: contentId, videoId: videoId)
        SleepTimer.shared.clearIfExpired()
        // Only asked when a choice needs it: TMDB learns nothing otherwise.
        if [controls.preferredAudioLanguage, controls.secondaryAudioLanguage].contains("original") {
            Task { [weak self] in
                let found = await kit.titleOriginalLanguage(type: type, contentId: contentId)
                self?.originalLanguage = found
            }
        }
        Task { [weak self] in
            let session = try? await kit.playbackExtras(contentId: contentId, videoId: videoId)
            self?.providerSession = session
            self?.session = session
            self?.chapterDuration = 0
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

    /// The style waiting to be saved, and whether a save is out.
    private var unsavedSubtitleStyle: SubtitleStyleSummary?
    private var savingSubtitleStyle = false

    /// Looks the content advisory up once, with the profile's "Parental guide" on and an IMDb id
    /// known (not for a Live TV channel); [parentalLines] has it when it comes.
    func loadParentalGuide() {
        guard !parentalGuideAsked, display.parentalGuide, !isLive, let imdbId = info?.imdbId, !imdbId.isEmpty else { return }
        parentalGuideAsked = true
        let kit = self.kit
        Task { [weak self] in
            let lines = (try? await kit.loadParentalGuide(imdbId: imdbId)) ?? []
            self?.parentalLines = lines
        }
    }

    /// Saves the subtitle style in the profile's settings: on the website, or on this Apple TV
    /// while it isn't signed in. Saves go one at a time, the latest style last, so a slower
    /// earlier one can't land over it; one the website refused says so, and the next change
    /// tries again.
    func saveSubtitleStyle(_ style: SubtitleStyleSummary) {
        unsavedSubtitleStyle = style
        guard !savingSubtitleStyle else { return }
        savingSubtitleStyle = true
        let kit = self.kit
        Task { [weak self] in
            while let next = self?.unsavedSubtitleStyle {
                self?.unsavedSubtitleStyle = nil
                if (try? await kit.saveSubtitles(next)) != true {
                    self?.say(tr("Couldn't save the subtitle style. Try again."))
                }
            }
            self?.savingSubtitleStyle = false
        }
    }

    /// mpv's commands that put Night mode's compressor and the volume boost in its audio filters, or take them out.
    func audioDynamicsCommands(nightMode: Bool, boostDb: Int) -> [[String]] {
        kit.audioDynamicsCommands(nightMode: nightMode, boostDb: Int32(boostDb))
    }

    // MARK: Tracks chosen for this title (kept on this Apple TV, as the Android TV keeps them)

    func rememberAudio(_ track: MPVTrack) {
        kit.rememberAudioTrack(contentId: contentId, language: track.language ?? "", name: track.memoryName)
    }

    func rememberSubtitlesOff() { kit.rememberSubtitlesOff(contentId: contentId) }

    func rememberSubtitle(_ track: MPVTrack) {
        // A loaded addon subtitle shows as an external track: it's kept by its link instead.
        guard !track.isExternal else { return }
        kit.rememberFileSubtitle(contentId: contentId, language: track.language ?? "", name: track.memoryName, forced: track.isForced)
    }

    func rememberSubtitle(_ subtitle: AddonSubtitleSummary) {
        kit.rememberAddonSubtitle(contentId: contentId, language: subtitle.language, url: subtitle.url)
    }

    /// The addon subtitle the profile's rules would show, handed to another player (Infuse);
    /// nil while the addons are answering, or when the rules say none or a track in the file.
    var externalSubtitleUrl: String? {
        guard addonSubtitlesLoaded else { return nil }
        return subtitles.decide(fileTracks: [], audioLanguage: nil, addons: addonSubtitles, addonsLoaded: true).addon?.url
    }

    /// An audio track chosen in Apple's player (its language and name; no codec to go by).
    func rememberAudio(language: String, name: String) {
        kit.rememberAudioTrack(contentId: contentId, language: language, name: name)
    }

    /// A subtitle track of the file chosen in Apple's player.
    func rememberFileSubtitle(language: String, name: String, forced: Bool) {
        kit.rememberFileSubtitle(contentId: contentId, language: language, name: name, forced: forced)
    }

    /// The audio track chosen for this title before, among Apple's player's (by language and
    /// name); -1 for none.
    func rememberedAudioIndex(languages: [String], names: [String]) -> Int {
        Int(kit.rememberedAudioIndex(contentId: contentId, languages: languages, names: names, codecs: names.map { _ in "" }))
    }

    /// The file subtitle chosen for this title before, among Apple's player's; -1 for none.
    func rememberedSubtitleIndex(languages: [String], names: [String], forced: [Bool]) -> Int {
        Int(kit.rememberedFileSubtitleIndex(
            contentId: contentId, languages: languages, names: names, forced: forced.map { KotlinBoolean(value: $0) }
        ))
    }

    /// The audio track chosen for this title before, among [tracks]; -1 for none.
    func rememberedAudioIndex(_ tracks: [MPVTrack]) -> Int {
        Int(kit.rememberedAudioIndex(
            contentId: contentId,
            languages: tracks.map { $0.language ?? "" },
            names: tracks.map(\.memoryName),
            codecs: tracks.map { $0.codec ?? "" }
        ))
    }

    /// What was chosen for subtitles for this title: "off", "file", "addon", or "" for nothing.
    var rememberedSubtitleKind: String { kit.rememberedSubtitleKind(contentId: contentId) }

    func rememberedSubtitleIndex(_ tracks: [MPVTrack]) -> Int {
        Int(kit.rememberedFileSubtitleIndex(
            contentId: contentId,
            languages: tracks.map { $0.language ?? "" },
            names: tracks.map(\.memoryName),
            forced: tracks.map { KotlinBoolean(value: $0.isForced) }
        ))
    }

    func rememberedAddonSubtitleIndex(_ subtitles: [AddonSubtitleSummary]) -> Int {
        Int(kit.rememberedAddonSubtitleIndex(contentId: contentId, urls: subtitles.map(\.url), languages: subtitles.map(\.language)))
    }

    /// Which of the file's audio tracks (by their languages, "" for none) has the first of
    /// [languages]; -1 for none, so the file's default stays.
    func audioTrackIndex(languages: [String], tracks: [String]) -> Int {
        Int(kit.audioTrackIndex(languages: languages, trackLanguages: tracks))
    }

    /// This Apple TV's languages in its order ("en", "fr"), for "Device language" audio.
    static var deviceLanguages: [String] {
        Locale.preferredLanguages.compactMap { identifier -> String? in
            let locale = Locale(identifier: identifier)
            guard let code = locale.language.languageCode?.identifier else { return nil }
            if code == "pt", locale.region?.identifier == "BR" { return "pt-br" }
            return code
        }
    }

    /// This Apple TV's language, for the profile's "Same as the TV" ("pt-BR" kept apart from "pt",
    /// as the website's list does).
    nonisolated static var deviceLanguage: String {
        let locale = Locale(identifier: Locale.preferredLanguages.first ?? "en")
        let code = locale.language.languageCode?.identifier ?? "en"
        if code == "pt", locale.region?.identifier == "BR" { return "pt-BR" }
        return code
    }

    /// The file's chapters, as mpv lists them. Chapters named like an intro, recap or credits give
    /// the Skip button its parts when IntroDB, AniSkip and Anime-Skip have none (the Android TV's
    /// chapter fallback); they're worked out once the length is known.
    func useChapters(_ chapters: [MPVChapter]) {
        guard chapters != self.chapters else { return }
        self.chapters = chapters
        chapterDuration = 0
    }

    private func applyChapters(duration: Double) {
        guard let base = providerSession else { return }
        chapterDuration = duration
        session = base.withChapters(
            starts: chapters.map { KotlinDouble(value: $0.time) },
            titles: chapters.map { $0.title ?? "" },
            durationSec: duration
        ) ?? base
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
        updatePreferNextTime(played: played)
        // Playback moving on means the title loaded and any seek to its resume point is done.
        if duration > 0, played > 0 { positioned = true }
        if duration > 0, !chapters.isEmpty, abs(duration - chapterDuration) >= 1 { applyChapters(duration: duration) }
        guard let session else { return }
        let moment = session.at(positionSec: position, durationSec: duration)
        if moment.autoSkip {
            seek(moment.autoSkipTarget)
            show(note: moment.autoSkipNote)
        }
        updatePreload(moment)
        updateUpNext(moment, played: played)
        updateRecommendations(moment)
        updateSkipButton(moment, controlsVisible: controlsVisible)
    }

    /// Asks for the next episode's sources once the shared rules say so ([PlaybackMoment.preloadNext]:
    /// a source timeout's worth before the Up Next card, at least 10 and at most 30 seconds).
    /// Not when the sleep timer stops at the end of this one, nor for a channel.
    private func updatePreload(_ moment: PlaybackMoment) {
        guard moment.preloadNext, preload == nil, let next, !isLive, !SleepTimer.shared.stopsAtEndOfTitle else { return }
        preload = SourcePreload(kit: kit, type: type, videoId: next.id)
    }

    /// The sources asked for ahead of time when [episode] is the one they're for; nil otherwise
    /// (another episode chosen in the Episodes panel, or nothing asked yet).
    func preloadedSources(for episode: EpisodeSummary) -> SourcePreload? {
        preload?.videoId == episode.id ? preload : nil
    }

    /// Looks the recommendations up ahead of time, then shows the card when it's due, as on the Android TV.
    private func updateRecommendations(_ moment: PlaybackMoment) {
        if moment.postPlayPrefetch, !recommendationsAsked {
            recommendationsAsked = true
            let kit = self.kit
            let contentId = self.contentId
            Task { [weak self] in
                let found = (try? await kit.loadPostPlay(contentId: contentId)) ?? []
                self?.recommendations = found
            }
        }
        // Seeking back before the card's time, or a sleep timer set for the title's end, takes it
        // away until it's due again; only Menu puts it aside for good.
        let due = moment.postPlay && !recommendations.isEmpty && !recommendationsDismissed && !SleepTimer.shared.stopsAtEndOfTitle
        if recommending != due { recommending = due }
    }

    /// The card was chosen: the player gives way to the recommendations.
    func openRecommendations() {
        guard !recommendations.isEmpty, !advancing else { return }
        advancing = true
        recommending = false
        recommend(recommendations)
    }

    /// Asks the addons for this video's sources again, for the Sources panel; once per playback.
    func loadSources() {
        // A channel's panel shows no other sources rather than waiting on ones never asked for.
        if isLive { sourcesLoaded = true }
        guard !sourcesAsked, !isLive else { return }
        sourcesAsked = true
        askSources()
    }

    /// What the addons answered for the Sources panel, for "Prefer this next time?".
    private var sourceAnswers: [AddonStreams] = []

    /// Refresh in the Sources panel: every addon is asked again (the Android TV's chip row).
    func refreshSources() {
        guard !isLive else { return }
        sourcesAsked = true
        askSources()
    }

    private func askSources() {
        sourcesTask?.cancel()
        let kit = self.kit
        let type = self.type
        let videoId = self.videoId
        sources = []
        sourcesLoaded = false
        sourceStatuses = kit.sourceStatuses(type: type, videoId: videoId, answers: [], finished: false)
        sourcesTask = Task { [weak self] in
            var answers: [AddonStreams] = []
            for await answer in kit.sources(type: type, videoId: videoId) {
                guard !Task.isCancelled else { return }
                answers.append(answer)
                self?.sourceAnswers = answers
                // Ranked by the profile's Stream Selection rules, as on the sources page.
                self?.sources = kit.rankSources(answers: answers).sources.filter { $0.source.url != nil }
                self?.sourceStatuses = kit.sourceStatuses(type: type, videoId: videoId, answers: answers, finished: false)
            }
            guard !Task.isCancelled else { return }
            self?.sourceStatuses = kit.sourceStatuses(type: type, videoId: videoId, answers: answers, finished: true)
            self?.sourcesLoaded = true
        }
    }

    /// A source chosen in the Sources panel: it plays from [position] in place of this one.
    func chooseSource(_ source: StreamSummary, at position: Double) {
        guard !advancing, source.url != nil else { return }
        advancing = true
        // Picked over Best match's choice: the next player offers "Prefer this next time?", as on the Android TV.
        kit.recordManualPick(source: source, answers: sourceAnswers)
        switchSource(source, positioned ? position : nil)
    }

    // MARK: - Queue

    /// The profile's play queue after what plays now (the Android TV's Queue panel).
    @Published private(set) var queue: [QueueSummary] = []
    /// What Remove or Clear all took out, with where it was, for Undo.
    @Published private(set) var removedFromQueue: [(item: QueueSummary, index: Int)] = []
    /// Set by the opener: another title (or another show's episode) from the queue starts from its page.
    var playQueued: (QueueSummary) -> Void = { _ in }

    func loadQueue() {
        queue = kit.queue().filter { $0.videoId != videoId }
    }

    /// A queue entry chosen: this show's episode starts as Up Next would; anything else from its page.
    func chooseQueued(_ item: QueueSummary) {
        guard !advancing else { return }
        if item.contentId == contentId,
           let episode = seasons.flatMap({ $0.episodes }).first(where: { $0.id == item.videoId }) {
            chooseEpisode(episode)
            return
        }
        advancing = true
        playQueued(item)
    }

    func removeQueued(_ item: QueueSummary) {
        guard let index = queue.firstIndex(where: { $0.videoId == item.videoId }) else { return }
        removedFromQueue = [(item: item, index: index)]
        queue.remove(at: index)
        kit.removeFromQueue(videoId: item.videoId) { [weak self] saved, _ in self?.queueSaved(saved) }
    }

    /// Clear all: what the queue shows here, so Undo can put back all of it.
    func clearQueue() {
        removedFromQueue = queue.enumerated().map { (item: $0.element, index: $0.offset) }
        let shown = queue.map(\.videoId)
        queue = []
        kit.clearQueue(videoIds: shown) { [weak self] saved, _ in self?.queueSaved(saved) }
    }

    /// Puts back what Remove or Clear all took out, in one change, in its order.
    func undoQueueRemoval() {
        guard let first = removedFromQueue.first else { return }
        let items = removedFromQueue.map(\.item)
        removedFromQueue = []
        kit.restoreToQueue(items: items, index: Int32(first.index)) { [weak self] saved, _ in self?.queueSaved(saved) }
    }

    func moveQueued(_ item: QueueSummary, up: Bool) {
        kit.moveInQueue(videoId: item.videoId, up: up) { [weak self] saved, _ in self?.queueSaved(saved) }
    }

    /// A queue change finished: read the queue again (a failed save shows what was kept) and
    /// say so when it wasn't saved.
    nonisolated private func queueSaved(_ saved: KotlinBoolean?) {
        let ok = saved?.boolValue == true
        Task { @MainActor [weak self] in
            self?.loadQueue()
            guard !ok, let self else { return }
            self.show(note: tr("Couldn't save the queue. Try again."))
            self.queueSaveFailed()
        }
    }

    /// An episode chosen in the Episodes panel: it starts as Up Next would start it, by a button press.
    func chooseEpisode(_ episode: EpisodeSummary) {
        guard !advancing, episode.id != videoId else { return }
        advancing = true
        playNext(episode, false)
    }

    /// Menu on the card: back to the film.
    func dismissRecommendations() {
        recommendationsDismissed = true
        recommending = false
    }

    private func updateSkipButton(_ moment: PlaybackMoment, controlsVisible: Bool) {
        let report = moment.buttonReportId
        let reportable = moment.hasButton && !report.isEmpty && !reportedMarkers.contains(report)
            && !reportingMarkers.contains(report) ? report : nil
        if reportableMarker != reportable { reportableMarker = reportable }
        // The Up Next card, or the recommendation, takes the place of Skip Ending; a marker
        // reported as wrong doesn't offer its Skip again.
        guard moment.hasButton, upNext == nil, !recommending, report.isEmpty || !reportedMarkers.contains(report) else {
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

    /// Reads [url]'s HLS master playlist for the Video quality menu; nothing for a file or a
    /// media playlist, or with fewer than two sizes.
    func loadQualities(of url: URL) {
        guard url.absoluteString.lowercased().contains(".m3u8") else { return }
        Task { [weak self, kit] in
            guard let answer = try? await URLSession.shared.data(from: url),
                  let playlist = String(data: answer.0, encoding: .utf8) else { return }
            self?.qualityOptions = kit.hlsQualityOptions(playlist: playlist).map(\.intValue)
        }
    }

    /// A height from the Video quality menu, or 0 for Auto (the profile's resolution cap).
    func chooseQuality(_ height: Int) {
        qualityChoice = height
        applyMaxHeight(Int(kit.hlsMaxHeight(choice: Int32(height), capHeight: display.maxVideoHeight)))
    }

    /// Asks the kit, once, for what the source picked from the list has that Best match's didn't.
    private func updatePreferNextTime(played: Double) {
        guard let sofar = preferPlayed else { return }
        preferPlayed = sofar + played
        guard sofar + played >= 4 else { return }
        preferPlayed = nil
        let offered = kit.takePreferenceSuggestions()
        guard !offered.isEmpty else { return }
        preferSuggestions = offered
        preferTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(PlayerSpeech.linger(12)) * 1_000_000_000)
            guard !Task.isCancelled else { return }
            self?.preferSuggestions = nil
        }
    }

    /// How "Prefer this next time?" names [suggestion], as on the Android TV.
    nonisolated static func preferenceLabel(_ suggestion: PreferenceSuggestionSummary) -> String {
        switch suggestion.kind {
        case "group": return tr("Group %@", suggestion.value)
        case "language": return tr("%@ audio", suggestion.value)
        case "size": return tr("Files up to %@ GB", suggestion.value)
        default: return suggestion.value
        }
    }

    /// Saves the offered suggestion at [index] in the profile's Stream Selection rules, and says so.
    func preferNextTime(_ index: Int) {
        guard let offered = preferSuggestions, offered.indices.contains(index) else { return }
        let label = Self.preferenceLabel(offered[index])
        dismissPreferNextTime()
        Task { [weak self, kit] in
            let saved = (try? await kit.savePreferenceSuggestion(index)) ?? false
            guard let self else { return }
            let text = saved ? tr("Best match will prefer: %@", label) : tr("Couldn’t save. Try again.")
            if let announce { announce(text) } else { show(note: text) }
        }
    }

    /// "Not now", Menu, or 12 seconds passing.
    func dismissPreferNextTime() {
        preferTask?.cancel()
        preferSuggestions = nil
    }

    /// Tells AniSkip the marker on screen is wrong, then puts its Skip button away, as the Android TV does.
    func reportMarker() {
        guard let id = reportableMarker else { return }
        reportingMarkers.insert(id)
        reportableMarker = nil
        dismissSkip()
        Task { [weak self, kit = self.kit] in
            let reported = (try? await kit.reportMarker(id)) ?? false
            guard let self else { return }
            self.reportingMarkers.remove(id)
            // Accepted: the marker stays put away. Not: the report is offered again.
            if reported { self.reportedMarkers.insert(id) }
            self.say(tr(reported ? "Reported the wrong marker. Thanks!" : "Couldn’t report the marker"))
        }
    }

    /// The Mark button, as on the Android TV: the first press records where the intro (a movie's
    /// end credits) starts, the next where it ends, and sends it to IntroDB. A press at or before
    /// the start recorded starts again from there.
    func markSkipSegment() {
        guard marking != nil, let position = lastPosition else { return }
        guard let start = markStart, position > start else {
            markStart = position
            say(tr("Start marked. Press again where it ends."))
            return
        }
        markStart = nil
        Task { [weak self, kit = self.kit, contentId = self.contentId, videoId = self.videoId] in
            let sent = (try? await kit.submitMarker(contentId: contentId, videoId: videoId, start: start, end: position)) ?? false
            self?.say(tr(sent ? "Marker sent to IntroDB" : "Couldn’t send the marker to IntroDB"))
        }
    }

    /// The Mark button's words: "Mark intro start", then "Mark intro end" (end credits for a movie).
    var markLabel: String? {
        guard let marking else { return nil }
        switch (marking.isMovie, markStart != nil) {
        case (true, false): return tr("Mark end credits start")
        case (true, true): return tr("Mark end credits end")
        case (false, false): return tr("Mark intro start")
        case (false, true): return tr("Mark intro end")
        }
    }

    private func say(_ text: String) {
        if let announce { announce(text) } else { show(note: text) }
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
        if let liveEnded {
            liveEnded()
            return true
        }
        if SleepTimer.shared.stopsAtEndOfTitle {
            SleepTimer.shared.set(nil)
            return false
        }
        if next != nil, asksStillWatching {
            askStillWatching()
            return true
        }
        // The end of a movie, or of a show's last aired episode: what to watch next.
        if next == nil, !recommendations.isEmpty, !recommendationsDismissed {
            openRecommendations()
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

    func show(note text: String) {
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

/// "Prefer this next time?", as the mpv player draws it: Up chooses what to prefer, Menu puts it
/// away, and it goes by itself after 12 seconds (the Android TV's prompt).
struct PreferNextTimeCard: View {
    let suggestions: [PreferenceSuggestionSummary]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Prefer this next time?").font(.headline)
            Text(verbatim: suggestions.map(PlayerExtrasModel.preferenceLabel).joined(separator: " · "))
                .font(.callout)
            Text("Press Up to choose").font(.caption2).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 32)
        .padding(.vertical, 20)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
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

/// "Up next in queue": the queue's next entry, over the scrubber while the controls show.
struct QueueUpNextCard: View {
    let item: QueueSummary

    var body: some View {
        HStack(spacing: 24) {
            AsyncImage(url: (item.backdrop ?? item.poster).flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(16 / 9, contentMode: .fill)
            } placeholder: {
                Color.white.opacity(0.1)
            }
            .frame(width: 160, height: 90)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 6) {
                Text("Up next in queue").font(.headline).foregroundStyle(.secondary)
                Text(item.name).font(.title3.bold()).lineLimit(1)
                if let subtitle = item.subtitle {
                    Text(subtitle).font(.callout).foregroundStyle(.secondary).lineLimit(1)
                }
                Text("Press Up to see the queue").font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: 420, alignment: .leading)
        }
        .padding(22)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
    }
}

/// The recommendation card, as the end of a movie nears: the first title TMDB or Trakt suggests.
struct RecommendationCard: View {
    let title: PostPlaySummary

    var body: some View {
        HStack(spacing: 24) {
            AsyncImage(url: (title.backdrop ?? title.poster).flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(16 / 9, contentMode: .fill)
            } placeholder: {
                Color.white.opacity(0.1)
            }
            .frame(width: 240, height: 135)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            VStack(alignment: .leading, spacing: 8) {
                Text("Watch next").font(.headline).foregroundStyle(.secondary)
                Text(title.name).font(.title3.bold()).lineLimit(2)
                Text("Select for more · Menu to keep watching").font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: 520, alignment: .leading)
        }
        .padding(28)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 24))
    }
}

/// Why TMDB suggests a title, as "Because you watched" and the card that ends a movie say it.
func suggestionReason(kind: String, name: String) -> String {
    switch kind {
    case SuggestionReasons.shared.COLLECTION: return tr("Also in %@", name)
    case SuggestionReasons.shared.DIRECTOR: return tr("Also directed by %@", name)
    case SuggestionReasons.shared.CREATOR: return tr("Also created by %@", name)
    case SuggestionReasons.shared.WRITER: return tr("Also written by %@", name)
    default: return tr("Also stars %@", name)
    }
}

/// What to watch next, full screen, once a movie (or a show's last aired episode) ends or its card
/// is chosen, as on the Android TV: the title's backdrop, why it's suggested and its plot, with
/// Play and Details, which open its page (Play starts it there), and the next suggestion. Menu closes.
struct PostPlayView: View {
    let titles: [PostPlaySummary]
    let open: (PostPlaySummary, Bool) -> Void
    let close: () -> Void
    /// MDBList's ratings for a title (none when they're off), as the Android TV's post-play window shows them.
    var ratingsOf: (PostPlaySummary) async -> [RatingBadge] = { _ in [] }
    /// The first suggestion's trailer to play by itself, or nil (trailer autoplay off, or none found).
    var trailerOf: (PostPlaySummary) async -> URL? = { _ in nil }
    /// How long the screen shows before that trailer starts (the Android TV's countdown).
    var trailerDelay: Duration = .seconds(5)

    @State private var index = 0
    @State private var ratings: [String: [RatingBadge]] = [:]
    /// The trailer playing behind the details, once it can play.
    @State private var trailer: AVPlayer?
    /// Off once a suggestion is changed or its trailer has played: it plays once, as on the Android TV.
    @State private var trailerAllowed = true
    @FocusState private var playFocused: Bool

    var body: some View {
        let title = titles[min(index, titles.count - 1)]
        ZStack(alignment: .bottomLeading) {
            backdrop(title)
            details(title)
                .padding(80)
        }
        .ignoresSafeArea()
        .onAppear { playFocused = true }
        .onExitCommand { close() }
        .onPlayPauseCommand(perform: stopsTrailer)
        .onVoiceOverStart { stopTrailer() }
        .task(id: title.id) {
            guard ratings[title.id] == nil else { return }
            let found = await ratingsOf(title)
            guard !Task.isCancelled else { return }
            ratings[title.id] = found
        }
        .task(id: index) { await playTrailer(of: title) }
        .onReceive(NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime)) { note in
            guard let item = note.object as? AVPlayerItem, item === trailer?.currentItem else { return }
            stopTrailer()
        }
        .onDisappear { stopTrailer() }
    }

    /// The suggestion's trailer, after the countdown, behind its details; once.
    private func playTrailer(of title: PostPlaySummary) async {
        guard trailerAllowed, TrailerMotion.allowed, trailer == nil else { return }
        try? await Task.sleep(for: trailerDelay)
        guard !Task.isCancelled, trailerAllowed, let url = await trailerOf(title), !Task.isCancelled, trailerAllowed, TrailerMotion.allowed else { return }
        let player = AVPlayer(url: url)
        player.play()
        withAnimation(.easeInOut(duration: 0.6)) { trailer = player }
    }

    /// Play/Pause stops the trailer while one plays.
    private var stopsTrailer: (() -> Void)? {
        guard trailer != nil else { return nil }
        return { stopTrailer() }
    }

    private func stopTrailer() {
        trailer?.pause()
        trailerAllowed = false
        withAnimation(.easeInOut(duration: 0.6)) { trailer = nil }
    }

    private func backdrop(_ title: PostPlaySummary) -> some View {
        ZStack {
            Color.black
            AsyncImage(url: (title.backdrop ?? title.poster).flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(contentMode: .fill)
            } placeholder: {
                Color.black
            }
            if let trailer {
                TrailerVideoLayer(player: trailer)
                    .transition(.opacity)
            }
            LinearGradient(colors: [.black.opacity(0.9), .black.opacity(0.2)], startPoint: .bottomLeading, endPoint: .topTrailing)
        }
        .id(title.id)
        .transition(.opacity)
    }

    private func details(_ title: PostPlaySummary) -> some View {
        VStack(alignment: .leading, spacing: 18) {
            Text(caption(title)).font(.headline).foregroundStyle(.secondary)
            if let logo = title.logo.flatMap(URL.init(string:)) {
                AsyncImage(url: logo) { image in
                    image.resizable().aspectRatio(contentMode: .fit)
                } placeholder: {
                    Text(title.name).font(.largeTitle.bold())
                }
                .frame(maxWidth: 560, maxHeight: 160, alignment: .leading)
            } else {
                Text(title.name).font(.largeTitle.bold()).lineLimit(2)
            }
            let facts = self.facts(title)
            if !facts.isEmpty {
                Text(facts).font(.callout).foregroundStyle(.secondary)
            }
            if let found = ratings[title.id], !found.isEmpty {
                HStack(spacing: 24) {
                    ForEach(found, id: \.provider) { rating in
                        Text(verbatim: rating.label + " " + rating.text)
                    }
                }
                .font(.callout)
                .foregroundStyle(.secondary)
            }
            if let overview = title.overview {
                Text(overview).font(.body).lineLimit(4).frame(maxWidth: 900, alignment: .leading)
            }
            buttons(title)
        }
    }

    private func buttons(_ title: PostPlaySummary) -> some View {
        HStack(spacing: 30) {
            Button {
                open(title, true)
            } label: {
                Label("Play", systemImage: "play.fill")
            }
            .focused($playFocused)
            Button {
                open(title, false)
            } label: {
                Label("Details", systemImage: "list.bullet.rectangle")
            }
            if titles.count > 1 {
                Button {
                    stopTrailer()
                    withAnimation(.easeInOut(duration: 0.3)) { index = (index + 1) % titles.count }
                } label: {
                    Label("Next suggestion", systemImage: "forward.end.fill")
                }
                Text(verbatim: "\(index + 1) / \(titles.count)").font(.callout).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .padding(.top, 12)
    }

    private func caption(_ title: PostPlaySummary) -> String {
        guard let kind = title.reasonKind, let name = title.reasonName else { return tr("Watch next") }
        return suggestionReason(kind: kind, name: name)
    }

    private func facts(_ title: PostPlaySummary) -> String {
        var parts: [String] = []
        if let year = title.releaseInfo { parts.append(year) }
        if let runtime = title.runtime { parts.append(runtime) }
        if let rating = title.imdbRating { parts.append("IMDb \(rating)") }
        parts.append(contentsOf: title.genres)
        return parts.joined(separator: " · ")
    }
}
