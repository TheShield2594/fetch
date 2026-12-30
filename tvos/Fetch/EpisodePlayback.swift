import FetchShared
import SwiftUI

/// Plays one source of a movie or episode with the player extras (skip segments, Up Next, the
/// sleep timer), and goes on to the next episode when Up Next starts it: its sources (asked for
/// before this one ends, with "Preload next episode") are picked by the profile's auto-play
/// rules ([FetchKit.nextEpisodePick]: the same release first, starting early when the best match
/// is good enough), and the next player opens in place of this one. A source that won't open is
/// followed by the next one Best match would take, with "Try the next stream when one fails".
/// A movie, or a show's last aired episode, ends on what to watch next, whose page opens in the
/// tab beneath.
struct EpisodePlayback: View {
    let meta: MetaDetail
    let stream: StreamSummary
    let videoId: String
    let title: String
    /// [stream] is the link that last played this video ("Reuse last link"): when it was kept,
    /// so it keeps its age. 0 otherwise.
    var reusedSavedAtMs: Int64 = 0
    /// Said over the player as it opens: why this source ("Same release as last episode").
    var note: String?
    /// Where [videoId] starts, when not its saved resume point: the beginning, for "Start from beginning".
    var resumeAt: ResumePoint? = nil

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openRoute) private var openRoute
    @State private var playing: Playing?
    /// "Resume from where?", asked before the player opens.
    @State private var choosing: ResumeChoiceSummary?
    /// What to watch next, in the player's place.
    @State private var recommending: [PostPlaySummary]?
    @State private var finding: EpisodeSummary?
    /// The Live TV channel whose source is being found, after a channel change in the player.
    @State private var tuning: LiveChannelSummary?
    /// The channel in [tuning] dropped and is being opened again, rather than changed to.
    @State private var reconnecting = false
    /// Times in a row the channel playing dropped and was opened again.
    @State private var drops = 0
    /// The [Playing] whose channel shows a picture, by id.
    @State private var liveOn: String?
    /// Reminders already said over the player.
    @State private var reminded: Set<String> = []
    /// Why the channel asked for couldn't play, said once the one before is back.
    @State private var couldNotTune: String?
    /// What the failure is about, when not the next episode: the channel that couldn't be tuned.
    @State private var failureTitle: String?
    @State private var failure: String?
    /// A kids profile's bedtime or daily limit stopped playback.
    @State private var blocked: ScreenTimeBlock?
    /// What a parent adding time goes back to: the title, or the next episode, that was stopped.
    @State private var afterGrant: (() -> Void)?
    /// Episodes whose start already updated the queue.
    @State private var queueSeeded: Set<String> = []
    /// Episodes that started on their own in a row, for a kids profile's autoplay cap.
    @State private var autoplayed = 0
    /// The title another source is being found for, after one failed.
    @State private var retrying: String?
    /// Each video's links that failed this time, so the next try skips them.
    @State private var failedUrls: [String: [String]] = [:]

    /// What is open in the player.
    private struct Playing: Identifiable {
        let videoId: String
        let title: String
        let stream: StreamSummary
        let extras: PlayerExtrasModel
        /// Where to start, when not the title's saved resume point: where a parent's added time
        /// goes on from.
        var resumeAt: ResumePoint?
        /// When [stream] was kept as the link to reuse, if it's that link; else 0.
        var reusedSavedAtMs: Int64 = 0

        /// Another source of the same video is another player.
        var id: String { Self.id(videoId: videoId, stream: stream) }

        static func id(videoId: String, stream: StreamSummary) -> String { videoId + "|" + (stream.url ?? "") }
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let playing {
                player(for: playing)
                    .id(playing.id)
            } else if let choosing {
                ResumeChoiceView(choice: choosing, title: title) { thisDevice in
                    store.kit.answerResumeChoice(videoId: videoId, thisDevice: thisDevice)
                    self.choosing = nil
                    begin()
                }
            } else if let recommending {
                PostPlayView(titles: recommending, open: { title, play in openRecommended(title, play: play) }, close: { dismiss() },
                             ratingsOf: { [kit = store.kit] title in (try? await kit.loadRatings(type: title.type, id: title.imdbId ?? title.id)) ?? [] },
                             trailerOf: { [kit = store.kit] title in
                                 guard let ids = try? await kit.loadPostPlayTrailerIds(type: title.type, id: title.id) else { return nil }
                                 return await kit.firstPlayableTrailer(ids)
                             },
                             trailerDelay: .milliseconds(store.kit.postPlayTrailerDelayMs))
            } else if let finding {
                VStack(spacing: 24) {
                    ProgressView()
                    Text(tr("Finding a source for %@…", "S\(finding.season) E\(finding.episode)")).font(.title3)
                }
            } else if let retrying {
                VStack(spacing: 24) {
                    ProgressView()
                    Text("Trying another source…").font(.title3)
                    Text(verbatim: retrying).foregroundStyle(.secondary)
                }
            } else if let tuning {
                VStack(spacing: 24) {
                    ProgressView()
                    Text(reconnecting ? tr("Reconnecting to %@…", tuning.name) : tr("Finding a source for %@…", tuning.name)).font(.title3)
                }
            } else if let blocked {
                ScreenTimeLimitView(block: blocked, onExit: { dismiss() }) {
                    // Checked again before anything plays: the added time may not have been
                    // enough (or saved), and the limit screen then stays.
                    if let block = store.kit.screenTimeBlock() {
                        self.blocked = block
                        return
                    }
                    self.blocked = nil
                    let resume = afterGrant
                    afterGrant = nil
                    resume?()
                }
            } else if let failure {
                VStack(spacing: 24) {
                    if let failureTitle {
                        Text(verbatim: failureTitle).font(.title2.bold())
                    } else {
                        Text("Couldn't play the next episode").font(.title2.bold())
                    }
                    Text(tr(failure)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Back") { dismiss() }
                }
                .padding(80)
            }
        }
        .announced(status)
        .onAppear {
            if playing == nil && choosing == nil && finding == nil && tuning == nil && retrying == nil && failure == nil && blocked == nil {
                AudioBoost.begin()
                let start = {
                    // Only for what you opened: one that follows on its own goes by the newest position.
                    if resumeAt == nil, !isLive, let choice = store.kit.resumeChoice(videoId: videoId) {
                        choosing = choice
                    } else {
                        begin()
                    }
                }
                if let block = store.kit.screenTimeBlock() {
                    afterGrant = start
                    blocked = block
                } else {
                    start()
                }
            }
        }
        // A programme with a reminder starting while something else plays is said over it; the
        // prompt to watch it waits for the player to close ([LiveReminderHost]).
        .task {
            while !Task.isCancelled {
                if let due = store.kit.dueLiveTvReminder(), !reminded.contains(due.key), let playing {
                    reminded.insert(due.key)
                    playing.extras.show(note: tr("%@ has started", due.title) + " · " + due.channelName)
                }
                try? await Task.sleep(nanoseconds: 15_000_000_000)
            }
        }
    }

    /// What shows in the player's place, for VoiceOver, in the order [body] picks it. The limit
    /// screen says its own.
    private var status: String? {
        if playing != nil || choosing != nil || recommending != nil { return nil }
        if let finding { return tr("Finding a source for %@…", "S\(finding.season) E\(finding.episode)") }
        if retrying != nil { return tr("Trying another source…") }
        if let tuning { return reconnecting ? tr("Reconnecting to %@…", tuning.name) : tr("Finding a source for %@…", tuning.name) }
        if blocked != nil { return nil }
        guard let failure else { return nil }
        return (failureTitle ?? tr("Couldn't play the next episode")) + ". " + tr(failure)
    }

    /// Opens the title in the player.
    private func begin() {
        open(videoId: videoId, title: title, stream: stream, resumeAt: resumeAt, reusedSavedAtMs: reusedSavedAtMs)
        if let note { playing?.extras.show(note: tr(note)) }
    }

    /// A channel from Live TV: playing it isn't watching a title, so it keeps no resume point and
    /// isn't recorded, scrobbled or queued, as the Android TV treats a channel from its guide. Its
    /// time still counts toward a kids profile's day.
    private var isLive: Bool { store.kit.isLiveChannel(type: meta.type, id: meta.id, videoId: videoId) }

    private func player(for item: Playing) -> some View {
        let live = isLive
        return PlayerView(
            link: item.stream.url ?? "",
            title: item.title,
            resume: item.resumeAt ?? (live ? ResumePoint(seconds: 0, percent: 0) : store.kit.resumePoint(videoId: item.videoId)),
            onProgress: { position, duration in
                if live {
                    store.kit.recordScreenTime(positionMs: position)
                } else {
                    store.kit.recordProgress(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                    // A source from the profile's media server hears where it got to (every ten seconds at most).
                    if let url = item.stream.url {
                        store.kit.reportMediaServerProgress(streamUrl: url, positionMs: position)
                    }
                }
                // A kids profile set to stop at its limit stops now, not at the end of the title.
                if store.kit.screenTimeHardStop, let block = store.kit.screenTimeBlock() {
                    // Time a parent adds goes on from exactly here: the saved resume point can be
                    // gone (near the end, the title counts as watched) or not yet kept (near the start).
                    let stoppedAt = ResumePoint(seconds: Double(position) / 1000, percent: 0)
                    afterGrant = { open(videoId: item.videoId, title: item.title, stream: item.stream, resumeAt: stoppedAt, reusedSavedAtMs: item.reusedSavedAtMs) }
                    blocked = block
                    playing = nil
                }
            },
            onPlayback: { event, position, duration in
                guard !live else {
                    // Only the screen-time count hears a channel stop, and a media server's
                    // channel, so the server closes its stream (it isn't marked watched).
                    if case .stopped = event {
                        store.kit.screenTimeStopped()
                        if let url = item.stream.url {
                            store.kit.reportToMediaServer(streamUrl: url, positionMs: position, durationMs: duration)
                        }
                    }
                    return
                }
                switch event {
                case .started:
                    store.kit.playbackStarted(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                    // A source from the profile's media server: the server shows this Apple TV playing it.
                    if let url = item.stream.url {
                        store.kit.reportMediaServerPlaying(streamUrl: url, positionMs: position, paused: false)
                    }
                    // The link to reuse next time, and the release the show plays from.
                    store.kit.sourceStarted(contentId: meta.id, videoId: item.videoId, source: item.stream, reusedSavedAtMs: item.reusedSavedAtMs)
                    // As on the Android TV: what starts leaves the queue, and the episode autoplay
                    // would play next leads it.
                    // Once per episode: playing on after a pause doesn't put back a next
                    // episode the viewer took out of the queue.
                    guard !queueSeeded.contains(item.videoId) else { break }
                    queueSeeded.insert(item.videoId)
                    let extras = item.extras
                    store.queueStarted(videoId: item.videoId) { extras.loadQueue() }
                    if let next = extras.next { store.seedQueue(meta: meta, next: next) { extras.loadQueue() } }
                case .paused:
                    store.kit.playbackPaused(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                    if let url = item.stream.url {
                        store.kit.reportMediaServerPlaying(streamUrl: url, positionMs: position, paused: true)
                    }
                case .stopped:
                    store.kit.playbackStopped(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                    // A source from the profile's media server hears where it stopped too.
                    if let url = item.stream.url {
                        store.kit.reportToMediaServer(streamUrl: url, positionMs: position, durationMs: duration)
                    }
                }
            },
            extras: item.extras,
            audioDelayMs: Int(item.stream.audioDelayMs)
        )
    }

    private func open(
        videoId: String, title: String, stream: StreamSummary, resumeAt: ResumePoint? = nil, reusedSavedAtMs: Int64 = 0,
        tuned: Tuned? = nil
    ) {
        // The point this player opens at, read once: progress saved while it loads (a zero
        // before the seek to it lands) can't move it, here or for a source switch.
        let live = isLive
        let id = Playing.id(videoId: videoId, stream: stream)
        let tuned = tuned ?? (live ? Tuned(channel: channel(videoId: videoId, title: title), previous: stream, back: nil) : nil)
        let startAt = resumeAt ?? (live ? nil : store.kit.resumePoint(videoId: videoId))
        let extras = PlayerExtrasModel(
            kit: store.kit, type: meta.type, contentId: meta.id, videoId: videoId,
            mayAutoplay: !live && store.kit.mayAutoplay(inARow: Int32(autoplayed))
        )
        extras.seasons = meta.seasons
        extras.isLive = live
        // A channel tuned with Channel Up or Down isn't the one this page shows.
        extras.info = live && videoId != self.videoId
            ? PlayerInfo(channel: title)
            : PlayerInfo(meta: meta, videoId: videoId)
        let lineup = store.liveLineup
        if live, lineup.count > 1, let index = lineup.firstIndex(where: { $0.videoId == videoId }) {
            extras.zap = { step in
                let target = lineup[((index + step) % lineup.count + lineup.count) % lineup.count]
                change(to: target, from: videoId, after: stream)
            }
            extras.channels = Array(lineup[index...] + lineup[..<index])
            extras.channelNumbers = store.kit.liveChannelNumbers(channels: lineup)
        }
        if live {
            // It played: Last channel goes back to it from the next one.
            extras.liveStarted = {
                store.liveStarted(videoId: videoId)
                store.kit.liveSourceStarted(type: meta.type, videoId: videoId, source: stream)
                liveOn = id
                // A channel that plays on for a while isn't dropping any more.
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: Self.stableNanoseconds)
                    if playing?.id == id, liveOn == id { drops = 0 }
                }
            }
            let last = store.lastLiveChannel(besides: videoId)
            extras.lastChannel = last?.channel
            if last != nil || !extras.channels.isEmpty {
                extras.tuneTo = { target in
                    // Last channel can be from another source: its own channels are stepped through then.
                    if !store.liveLineup.contains(where: { $0.key == target.key }), let last, last.channel.key == target.key {
                        store.liveLineup = last.lineup
                    }
                    change(to: target, from: videoId, after: stream)
                }
            }
        }
        if let tuned {
            extras.recoverFromFailure = { started, manual in
                if manual {
                    playing = nil
                    Task { await tune(tuned.failing(stream.url)) }
                } else {
                    channelStopped(tuned, stream: stream, started: started)
                }
                return true
            }
            // A channel has no end: one that ends has dropped.
            extras.liveEnded = { channelStopped(tuned, stream: stream, started: true) }
        }
        extras.close = { dismiss() }
        extras.switchSource = { source, position in
            // The player closes (saving where it got to and reporting the stop), then the other
            // source opens from the same point.
            // Before playback had a position, the point this player opened at still applies.
            let from = position.map { ResumePoint(seconds: $0, percent: 0) } ?? startAt
            playing = nil
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 100_000_000)
                let reopen = { open(videoId: videoId, title: title, stream: source, resumeAt: from) }
                // The sleep timer ran out during the switch: stop here.
                if SleepTimer.shared.hasExpired {
                    SleepTimer.shared.set(nil)
                    dismiss()
                    return
                }
                // A kids profile's limit reached by the last save: the limit screen stays, and
                // time a parent adds plays the chosen source.
                if blocked != nil {
                    afterGrant = reopen
                    return
                }
                if let block = store.kit.screenTimeBlock() {
                    afterGrant = reopen
                    blocked = block
                    return
                }
                reopen()
            }
        }
        extras.recommend = { titles in
            // A channel that stops has nothing to suggest after it.
            if live {
                dismiss()
                return
            }
            // The player closes (saving where it got to and reporting the stop) for the page.
            recommending = titles
            playing = nil
        }
        extras.playQueued = { queued in
            let route: Route = .playVideo(type: queued.contentType, id: queued.contentId, name: queued.name, videoId: queued.videoId)
            let opener = openRoute
            dismiss()
            // Once the player's cover has gone, as for a recommendation.
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 400_000_000)
                opener?.callAsFunction(route)
            }
        }
        // Weak: the model keeps this closure.
        extras.playNext = { [weak extras] next, automatic in
            autoplayed = automatic ? autoplayed + 1 : 0
            let preload = extras?.preloadedSources(for: next)
            Task { await playNext(next, after: stream, from: videoId, preload: preload) }
        }
        if !live {
            extras.recoverFromFailure = { started, manual in
                tryAnotherSource(videoId: videoId, title: title, failed: stream, started: started, manual: manual, resumeAt: startAt)
            }
        }
        finding = nil
        liveOn = nil
        playing = Playing(videoId: videoId, title: title, stream: stream, extras: extras, resumeAt: startAt, reusedSavedAtMs: reusedSavedAtMs)
        // The channel's last stream has a few seconds to show a picture before its sources are
        // asked: live addresses often carry a token that has run out.
        if live, let tuned, drops == 0, let url = stream.url, store.kit.rememberedLiveSource(type: meta.type, videoId: videoId)?.url == url {
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: UInt64(store.kit.liveStartTimeoutMs) * 1_000_000)
                if playing?.id == id, liveOn != id { channelStopped(tuned, stream: stream, started: false) }
            }
        }
    }

    /// How long a channel plays before its drops are forgotten.
    private static let stableNanoseconds: UInt64 = 30_000_000_000

    /// The channel [videoId] as Live TV listed it, else as this page opened it (from Search).
    private func channel(videoId: String, title: String) -> LiveChannelSummary {
        store.liveChannel(videoId: videoId)
            ?? LiveChannelSummary(key: "|" + videoId, videoId: videoId, type: meta.type, name: title, number: nil, logo: nil, overview: nil)
    }

    /// The channel's stream ended, failed or never showed a picture. One that was playing is
    /// opened again after 1, 2 and then 4 seconds, as on the Android TV; then, or when it never
    /// started, its next source is tried.
    private func channelStopped(_ asked: Tuned, stream: StreamSummary, started: Bool) {
        let wait = store.kit.liveReconnectDelayMs(tries: Int32(drops))
        guard started || drops > 0, wait >= 0 else {
            if let url = stream.url { store.kit.liveSourceFailed(type: meta.type, videoId: asked.channel.videoId, url: url) }
            drops = 0
            playing = nil
            Task { await tune(asked.failing(stream.url)) }
            return
        }
        drops += 1
        reconnecting = true
        tuning = asked.channel
        playing = nil
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000)
            guard reconnecting, tuning?.key == asked.channel.key else { return }
            reconnecting = false
            // A media server closed its stream with the player: it is asked for another.
            guard store.kit.reopensLiveSource(videoId: asked.channel.videoId) else {
                await tune(asked)
                return
            }
            tuning = nil
            if stopsForTimer() { return }
            if let block = store.kit.screenTimeBlock() {
                afterGrant = { Task { await tune(asked) } }
                blocked = block
                return
            }
            open(videoId: asked.channel.videoId, title: asked.channel.name, stream: stream, tuned: asked)
        }
    }

    /// The sleep timer ran out while nothing played: stops here.
    private func stopsForTimer() -> Bool {
        guard SleepTimer.shared.hasExpired else { return false }
        SleepTimer.shared.set(nil)
        dismiss()
        return true
    }

    /// Most sources tried on their own after failures in a row, before the error shows.
    private static let automaticTries = 5

    /// [failed] didn't open [videoId] ([started] false), or stopped mid-way: true when another
    /// source opens in its place, the next one Best match would take
    /// ([FetchKit.sourceAfterFailure]). On its own only with the profile's "Try the next stream
    /// when one fails", for a source that never started; always when [manual] (the error
    /// screen's button). A link that never started isn't reused next time.
    private func tryAnotherSource(videoId: String, title: String, failed: StreamSummary, started: Bool, manual: Bool, resumeAt: ResumePoint?) -> Bool {
        guard let url = failed.url else { return false }
        if !started { store.kit.sourceFailed(videoId: videoId, url: url) }
        var tried = failedUrls[videoId] ?? []
        if !tried.contains(url) { tried.append(url) }
        failedUrls[videoId] = tried
        guard manual || (!started && store.kit.nextSourceOnFailure && tried.count <= Self.automaticTries) else { return false }
        retrying = title
        playing = nil
        Task { @MainActor in
            let sources = SourcePreload(kit: store.kit, type: meta.type, videoId: videoId)
            for await _ in sources.updates() {}
            guard retrying == title else { return }
            retrying = nil
            if SleepTimer.shared.hasExpired {
                SleepTimer.shared.set(nil)
                dismiss()
                return
            }
            // After playing a while, from where it got to (the closed player saved it).
            let from = started ? nil : resumeAt
            let reopen = { (source: StreamSummary) in
                open(videoId: videoId, title: title, stream: source, resumeAt: from)
                playing?.extras.show(note: source.addonName)
            }
            guard let source = store.kit.sourceAfterFailure(answers: sources.answers, failedUrls: tried), source.url != nil else {
                failureTitle = title
                failure = tr("No other source could be played.")
                return
            }
            if let block = store.kit.screenTimeBlock() {
                afterGrant = { reopen(source) }
                blocked = block
                return
            }
            reopen(source)
        }
        return true
    }

    /// Closes the player and opens [title]'s page in the tab beneath; [play] starts it there, as on the Android TV.
    private func openRecommended(_ title: PostPlaySummary, play: Bool) {
        let route: Route = play
            ? .play(type: title.type, id: title.id, name: title.name)
            : .detail(type: title.type, id: title.id, name: title.name)
        let opener = openRoute
        dismiss()
        // Once the player's cover has gone: a page pushed under a closing cover can be lost.
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 400_000_000)
            opener?.callAsFunction(route)
        }
    }

    /// Closes this episode's player (it saves where it got to and reports the stop), then finds
    /// the next one's source and opens it: from [preload], the sources asked for while
    /// [fromVideoId] played, when there are some. It opens as soon as the profile's auto-play
    /// rules pick one ([FetchKit.nextEpisodePick]), without waiting on slower addons.
    private func playNext(_ next: EpisodeSummary, after previous: StreamSummary, from fromVideoId: String, preload: SourcePreload?) async {
        finding = next
        playing = nil
        let kit = store.kit
        let sources = preload ?? SourcePreload(kit: kit, type: meta.type, videoId: next.id)
        var pick: NextEpisodePickSummary?
        for await answers in sources.updates() {
            guard finding?.id == next.id else { return }
            let early = kit.nextEpisodePick(answers: answers, previous: previous, contentId: meta.id, fromVideoId: fromVideoId, toVideoId: next.id, finished: false)
            if early.source != nil {
                pick = early
                break
            }
        }
        guard finding?.id == next.id else { return }
        let chosen = pick ?? kit.nextEpisodePick(answers: sources.answers, previous: previous, contentId: meta.id, fromVideoId: fromVideoId, toVideoId: next.id, finished: true)
        // The sleep timer ran out while the source was found: stop here.
        if SleepTimer.shared.hasExpired {
            SleepTimer.shared.set(nil)
            dismiss()
            return
        }
        // A kids profile's bedtime or daily limit came while the last episode played.
        if let block = store.kit.screenTimeBlock() {
            finding = nil
            afterGrant = { Task { await playNext(next, after: previous, from: fromVideoId, preload: sources) } }
            blocked = block
            return
        }
        let episode = "S\(next.season) E\(next.episode)"
        guard let source = chosen.source, source.url != nil else {
            finding = nil
            failure = chosen.onlySameGroup
                ? tr("None of your addons had %@ from the same release as the last episode.", episode)
                : tr("None of your addons had a source Fetch can play for %@.", episode)
            return
        }
        open(videoId: next.id, title: "\(meta.name) · \(episode) · \(next.title)", stream: source)
        if let note = chosen.note { playing?.extras.show(note: tr(note)) }
    }

    /// A channel change from the player: what it is after, and what went wrong so far.
    private struct Tuned {
        let channel: LiveChannelSummary
        /// The source the channel before played from: the same release is taken first.
        let previous: StreamSummary
        /// The channel to go back to when this one can't play; nil when it is that channel.
        let back: LiveChannelSummary?
        /// Its sources that failed.
        var failedUrls: [String] = []

        func failing(_ url: String?) -> Tuned {
            var next = self
            if let url { next.failedUrls.append(url) }
            return next
        }
    }

    /// Most sources of a channel tried before going back to the one before.
    private static let channelTries = 3

    /// Changes from the channel [videoId], playing from [stream], to [channel].
    private func change(to channel: LiveChannelSummary, from videoId: String, after stream: StreamSummary) {
        couldNotTune = nil
        drops = 0
        Task { await tune(Tuned(channel: channel, previous: stream, back: store.liveChannel(videoId: videoId))) }
    }

    /// Closes the channel's player (its stream is let go), then plays the channel asked for from
    /// the stream that last played on it, else the first source that comes in, as the Android
    /// TV's Channel Up and Down tune, without waiting on slower addons. After a source failed,
    /// from the next one Best match would take.
    /// A channel nothing plays goes back to the one before, saying so.
    private func tune(_ asked: Tuned) async {
        let channel = asked.channel
        reconnecting = false
        tuning = channel
        playing = nil
        var answers: [AddonStreams] = []
        var found: StreamSummary?
        if asked.failedUrls.isEmpty { found = store.kit.rememberedLiveSource(type: channel.type, videoId: channel.videoId) }
        if found == nil, asked.failedUrls.count < Self.channelTries {
            for await answer in store.kit.sources(type: channel.type, videoId: channel.videoId) {
                guard tuning?.key == channel.key else { return }
                answers.append(answer)
                let first: StreamSummary? = asked.failedUrls.isEmpty
                    ? store.kit.nextEpisodeSource(answers: answers, previous: asked.previous)
                    : store.kit.sourceAfterFailure(answers: answers, failedUrls: asked.failedUrls)
                if let first, first.url != nil {
                    found = first
                    break
                }
            }
        }
        guard tuning?.key == channel.key else { return }
        tuning = nil
        // A media server opened a stream for each source it listed: only the one that plays stays.
        store.kit.releaseLiveSources(playingUrl: found?.url)
        if SleepTimer.shared.hasExpired {
            SleepTimer.shared.set(nil)
            dismiss()
            return
        }
        if let block = store.kit.screenTimeBlock() {
            store.kit.releaseLiveSources(playingUrl: nil)
            afterGrant = { Task { await tune(asked) } }
            blocked = block
            return
        }
        guard let source = found, source.url != nil else {
            let reason = asked.failedUrls.isEmpty
                ? tr("None of your addons had a source Fetch can play for %@.", channel.name)
                : tr("No other source could be played.")
            if let back = asked.back, back.key != channel.key {
                couldNotTune = "\(channel.name): \(reason)"
                // Last channel may have changed to another source's channels: back to its own.
                if !store.liveLineup.contains(where: { $0.key == back.key }),
                   let left = store.lastLiveChannel(besides: channel.videoId), left.channel.key == back.key {
                    store.liveLineup = left.lineup
                }
                await tune(Tuned(channel: back, previous: asked.previous, back: nil))
                return
            }
            couldNotTune = nil
            failureTitle = channel.name
            failure = reason
            return
        }
        open(videoId: channel.videoId, title: channel.name, stream: source, tuned: asked)
        if let couldNotTune {
            playing?.extras.show(note: couldNotTune)
            playing?.extras.openingAlert = couldNotTune
            self.couldNotTune = nil
        } else {
            playing?.extras.show(note: channel.name)
        }
    }

    static func message(for block: ScreenTimeBlock) -> String {
        block.bedtime ? tr("It’s bedtime. See you tomorrow!") : tr("Today’s screen time is used up. See you tomorrow!")
    }
}

/// "That's all for today", as on the Android TV: a kids profile reached its daily screen time or
/// bedtime. A parent, with the main profile's PIN when it has one, adds 15 or 30 minutes or lifts
/// the limits until midnight ([onGranted]); otherwise [onExit].
struct ScreenTimeLimitView: View {
    let block: ScreenTimeBlock
    let onExit: () -> Void
    let onGranted: () -> Void

    @EnvironmentObject private var store: AddonStore
    @State private var choosing = false
    @State private var asking: PinRequest?

    var body: some View {
        VStack(spacing: 24) {
            Text("That’s all for today").font(.title2.bold())
            Text(choosing ? tr("How much more time?") : EpisodePlayback.message(for: block))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            if choosing {
                ForEach([15, 30], id: \.self) { minutes in
                    Button(tr("+%@ min", String(minutes))) {
                        store.kit.addScreenTime(minutes: Int32(minutes))
                        onGranted()
                    }
                }
                Button("No limit for the rest of today") {
                    store.kit.liftScreenTimeForToday()
                    onGranted()
                }
                Button("Back") { choosing = false }
            } else {
                Button("OK", action: onExit)
                Button("More time (parent)") {
                    if let parent = store.kit.parentProfile() {
                        asking = PinRequest(profile: parent)
                    } else {
                        choosing = true
                    }
                }
            }
        }
        .padding(80)
        .announced(tr("That’s all for today") + ". " + (choosing ? tr("How much more time?") : EpisodePlayback.message(for: block)))
        .fullScreenCover(item: $asking) { request in
            PinEntryView(profile: request.profile, purpose: .parent) {
                asking = nil
                choosing = true
            }
        }
    }
}

/// "Resume from where?", as on the Android TV: this Apple TV's own position, or the newer one from
/// a tracker, a media server or another device, which is focused first.
private struct ResumeChoiceView: View {
    let choice: ResumeChoiceSummary
    let title: String
    let choose: (_ thisDevice: Bool) -> Void

    @FocusState private var otherFocused: Bool

    var body: some View {
        VStack(spacing: 32) {
            Text(verbatim: title).font(.title3).foregroundStyle(.secondary).lineLimit(1)
            Text("Resume from where?").font(.title2.bold())
            VStack(spacing: 20) {
                Button { choose(false) } label: {
                    Text(verbatim: Self.clock(choice.otherSeconds) + " · " + tr(choice.origin)).frame(minWidth: 520)
                }
                .focused($otherFocused)
                Button { choose(true) } label: {
                    Text(tr("%@ · this TV", Self.clock(choice.deviceSeconds))).frame(minWidth: 520)
                }
            }
        }
        .padding(80)
        .defaultFocus($otherFocused, true)
    }

    /// "12:34", or "1:02:03" past an hour.
    private static func clock(_ seconds: Double) -> String {
        let total = max(Int(seconds), 0)
        let hours = total / 3600, minutes = (total % 3600) / 60, rest = total % 60
        return hours > 0 ? String(format: "%d:%02d:%02d", hours, minutes, rest) : String(format: "%d:%02d", minutes, rest)
    }
}
