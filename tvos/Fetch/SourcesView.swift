import FetchShared
import SwiftUI

/// Every addon's sources for one movie or episode, ranked best first as they answer, with
/// "Play best match" on top: the same Stream Selection rules and chips as the other apps.
/// With "Reuse binge group", Best match takes the release the show last played from. A Simple profile
/// never sees the list: "Getting it ready…", then the best match plays (or the last link), and
/// leaving the player goes back to the title's page, as on the Android TV.
///
/// Play picks by itself as on the Android TV: with "Reuse last link" the link that last played it
/// starts at once; with "Auto stream selection" set to First source, Best match or Regex match (or
/// a show's remembered release), "Finding stream source" shows while the addons answer, up to the
/// profile's wait, then the pick plays and leaving the player goes back to the title's page. "Play
/// now" starts the best so far and "Show all sources" (or nothing fitting) shows the list.
///
/// A live channel plays at once, whatever auto-play is set to for films and shows: the stream that
/// last played on it, else the first source that comes in. It shows its list only when asked
/// ([manual]) or when nothing plays.
struct SourcesView: View {
    let meta: MetaDetail
    let videoId: String
    let title: String
    /// Plays from the beginning rather than the saved resume point ("Start from beginning").
    var fromStart = false
    /// "Play manually": the list, without Play's own pick or the last link starting by itself.
    var manual = false

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.closeRoutes) private var closeRoutes
    @State private var answers: [AddonStreams] = []
    @State private var ranked: RankedSources?
    @State private var finished = false
    @State private var playing: StreamSummary?
    /// The link that last played this ("Reuse last link"), read as the page opens.
    @State private var reusable: ReusableLinkSummary?
    /// What Play best match starts, and why when it isn't simply the best match.
    @State private var bestPick: PlayPickSummary?
    /// When [playing] is the reused link, when it was kept; else 0.
    @State private var playingReusedAt: Int64 = 0
    /// Why [playing] was picked, said as it opens.
    @State private var playingNote: String?
    /// The source waiting for "where to play it?".
    @State private var choosing: StreamSummary?
    @State private var openFailed: String?
    /// How badges show, synced from the website as on the Android TV app.
    @State private var badges: BadgeDisplay?
    /// What a rule from a source's menu changed, or that it couldn't be saved.
    @State private var ruleNotice: String?
    /// Rules saved or not: the same notice is said again for each.
    @State private var ruleNotices = 0
    @AppStorage(SourcePlayerChoice.key) private var preferred = SourcePlayerChoice.ask.rawValue

    /// A Simple profile's Play has started what it found.
    @State private var simpleStarted = false
    /// A Simple profile's wait for slower addons is over: the next playable answer starts.
    @State private var simpleWaitOver = false

    /// Play is picking a source by itself ("Auto stream selection"): "Finding stream source" shows.
    @State private var autoPlaying = false
    /// When Play was pressed, for the profile's wait.
    @State private var autoStartedAt = Date()
    /// What plays was picked by Play itself: leaving the player goes back to the title's page.
    @State private var autoPicked = false

    var body: some View {
        Group {
            if store.isSimple {
                simpleView
            } else if autoPlaying {
                autoPlayView
            } else {
                sourcesList
            }
        }
        .navigationTitle(meta.name)
        .announced(playing == nil ? searchStatus : nil)
        .announced(ruleNotice, count: ruleNotices)
        .confirmationDialog(
            "Play this source in",
            isPresented: Binding(get: { choosing != nil }, set: { if !$0 { choosing = nil } }),
            presenting: choosing
        ) { stream in
            Button("Fetch") { playing = stream }
            ForEach(ExternalPlayer.installed) { player in
                Button(player.name) { openExternally(stream, in: player) }
            }
        } message: { stream in
            Text("Another player won't update Continue Watching.")
        }
        .alert("Couldn't open the player", isPresented: Binding(get: { openFailed != nil }, set: { if !$0 { openFailed = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(openFailed ?? "")
        }
        .task {
            badges = store.kit.badgeDisplay()
            if isLive, !manual {
                if let last = store.kit.rememberedLiveSource(type: meta.type, videoId: videoId) {
                    if store.isSimple {
                        startSimple(last)
                    } else {
                        autoPicked = true
                        select(last)
                    }
                    // Its sources are asked for if it doesn't play ([EpisodePlayback]).
                    if playing != nil { return }
                } else if !store.isSimple {
                    autoPlaying = true
                }
            }
            reusable = isLive ? nil : store.kit.reusableLink(videoId: videoId)
            if store.isSimple, let reusable {
                startSimple(reusable.source, reusedAt: reusable.savedAtMs)
            } else if let reusable, !manual {
                // "Reuse last link": Play starts it at once, as on the Android TV.
                autoPicked = true
                select(reusable.source, reusedAt: reusable.savedAtMs)
            } else if !store.isSimple, !manual, !isLive, store.kit.autoPlayActive(contentId: meta.id, videoId: videoId) {
                autoStartedAt = Date()
                autoPlaying = true
            }
            for await answer in store.kit.sources(type: meta.type, videoId: videoId) {
                answers.append(answer)
                // Ranked by the profile's Stream Selection rules, synced from the website.
                rank()
                if simpleWaitOver || (isLive && !manual) { startSimpleBest() }
                checkAutoPlay()
                // A media server opens a stream for each source it lists: none once a channel plays.
                if isLive, playing != nil { return }
            }
            finished = true
            startSimpleBest()
            checkAutoPlay()
        }
        // Play's own pick looks again when the profile's wait is up, and gives up on a pick after
        // the Android TV's hard timeout, so the list shows whatever the addons do.
        .task {
            let wait = store.kit.autoPlayWaitMs
            if wait > 0 {
                try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000)
                guard !Task.isCancelled else { return }
                checkAutoPlay()
            }
            let hard = store.kit.autoPlayHardTimeoutMs - wait
            guard hard > 0 else { return }
            try? await Task.sleep(nanoseconds: UInt64(hard) * 1_000_000)
            guard !Task.isCancelled else { return }
            checkAutoPlay()
        }
        // A Simple profile doesn't wait on slow addons past the profile's auto-play timeout.
        .task {
            guard store.isSimple else { return }
            try? await Task.sleep(nanoseconds: UInt64(max(store.kit.sourceTimeoutMs, 0)) * 1_000_000)
            guard !Task.isCancelled else { return }
            simpleWaitOver = true
            startSimpleBest()
        }
        // A media server's live channel was opened for this list: leaving without playing lets it go.
        .onDisappear { store.kit.releaseLiveSources(playingUrl: playing?.url) }
        .fullScreenCover(item: $playing, onDismiss: {
            store.refreshProgress()
            // Back from the player on a Simple profile goes Home, as on the Android TV: not the
            // title's page, nor a list it never saw.
            if store.isSimple {
                if let closeRoutes { closeRoutes() } else { dismiss() }
                store.goHome()
            } else if autoPicked {
                // Play picked it: back to the title's page, as on the Android TV.
                dismiss()
            }
        }) { stream in
            // With skip segments, Up Next and the sleep timer; it goes on to the next episodes itself.
            EpisodePlayback(meta: meta, stream: stream, videoId: videoId, title: title,
                            reusedSavedAtMs: playingReusedAt,
                            note: playingNote,
                            resumeAt: fromStart ? ResumePoint(seconds: 0, percent: 0) : nil)
        }
    }

    private var isLive: Bool { store.kit.isLiveChannel(type: meta.type, id: meta.id, videoId: videoId) }

    /// How the search is going, for VoiceOver: not each addon's answer, only looking and how it ended.
    private var searchStatus: String? {
        if !finished { return store.isSimple ? tr("Getting it ready…") : tr("Finding stream source") }
        if store.isSimple {
            return bestPick == nil && !simpleStarted ? noneFound : nil
        }
        let found = answers.reduce(0) { $0 + $1.streams.count }
        return found == 0 ? noneFound : trCount("%ld sources", found)
    }

    private var noneFound: String {
        answers.isEmpty ? tr("None of your addons offer sources for this.") : tr("No addon found a source.")
    }

    /// A Simple profile's Play while the addons answer, or why nothing can play.
    private var simpleView: some View {
        VStack(spacing: 30) {
            if finished && bestPick == nil && !simpleStarted {
                Text(noneFound).font(.title3)
                Button("Back") { dismiss() }
            } else {
                ProgressView()
                Text("Getting it ready…").font(.title3)
                Text(verbatim: title).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    /// "Finding stream source" while Play picks by itself: the title, how many addons answered,
    /// and the Android TV's two ways out of the wait.
    private var autoPlayView: some View {
        VStack(spacing: 30) {
            ProgressView()
            Text("Finding stream source").font(.title3)
            Text(verbatim: title).foregroundStyle(.secondary)
            Text(tr("Asking your addons… %@ answered", String(answers.count)))
                .font(.callout)
                .foregroundStyle(.secondary)
            HStack(spacing: 30) {
                if let bestPick {
                    Button("Play now") {
                        autoPlaying = false
                        autoPicked = true
                        select(bestPick.source, note: bestPick.note)
                    }
                }
                Button("Show all sources") { autoPlaying = false }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var sourcesList: some View {
        List {
            Section {
                Text(title).font(.headline)
                if let ruleNotice {
                    Text(verbatim: ruleNotice).font(.callout).foregroundStyle(.secondary)
                }
                if !finished {
                    HStack(spacing: 16) {
                        ProgressView()
                        Text(tr("Asking your addons… %@ answered", String(answers.count))).foregroundStyle(.secondary)
                    }
                }
                if let reusable {
                    Button {
                        select(reusable.source, reusedAt: reusable.savedAtMs)
                    } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Plays your last link").font(.headline)
                            Text(verbatim: "\(reusable.source.addonName) · \(Self.age(of: reusable.savedAtMs))")
                                .font(.caption).foregroundStyle(.secondary)
                            SourceChips(chips: reusable.source.chips)
                        }
                    }
                }
                if let bestPick {
                    let best = bestPick.source
                    Button {
                        select(best, note: bestPick.note)
                    } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Play best match").font(.headline)
                            if let note = bestPick.note {
                                Text(verbatim: "\(best.addonName) · \(tr(note))").font(.caption).foregroundStyle(.secondary)
                            } else {
                                Text(best.addonName).font(.caption).foregroundStyle(.secondary)
                            }
                            SourceChips(chips: best.chips)
                        }
                    }
                }
            }
            if let ranked, !ranked.sources.isEmpty {
                Section("All sources, best first") {
                    ForEach(Array(ranked.sources.enumerated()), id: \.offset) { _, item in
                        sourceRow(item)
                    }
                }
            }
            let failed = answers.filter { $0.error != nil }
            if !failed.isEmpty {
                Section("Didn't answer") {
                    ForEach(Array(failed.enumerated()), id: \.offset) { _, answer in
                        LabeledContent(answer.addonName, value: tr(answer.error ?? ""))
                    }
                }
            }
            if finished && answers.allSatisfy({ $0.streams.isEmpty }) {
                Text(noneFound).foregroundStyle(.secondary)
            }
        }
    }
}

extension SourcesView {
    /// "2 hours ago", for the reused link.
    private static func age(of savedAtMs: Int64) -> String {
        RelativeDateTimeFormatter().localizedString(for: Date(timeIntervalSince1970: Double(savedAtMs) / 1000), relativeTo: Date())
    }

    /// A Simple profile plays in Fetch at once: no choice of player, no list.
    private func startSimple(_ stream: StreamSummary, reusedAt: Int64 = 0, note: String? = nil) {
        guard !simpleStarted else { return }
        simpleStarted = true
        playingReusedAt = reusedAt
        playingNote = note
        playing = stream
    }

    /// A Simple profile's Play starts Best match's pick once the addons have answered or the
    /// wait is up; nothing yet when none can play.
    private func startSimpleBest() {
        guard store.isSimple, let bestPick else { return }
        startSimple(bestPick.source, note: bestPick.note)
    }

    /// Play's own pick for the answers so far: plays it, keeps waiting, or shows the list.
    private func checkAutoPlay() {
        guard autoPlaying else { return }
        if isLive {
            if let bestPick {
                autoPlaying = false
                autoPicked = true
                select(bestPick.source)
            } else if finished {
                autoPlaying = false
            }
            return
        }
        let elapsed = Int64(Date().timeIntervalSince(autoStartedAt) * 1000)
        let decision = store.kit.autoPlayDecision(
            type: meta.type, answers: answers, contentId: meta.id, videoId: videoId,
            finished: finished, elapsedMs: elapsed
        )
        if let source = decision.source {
            autoPlaying = false
            autoPicked = true
            select(source, note: decision.note)
        } else if !decision.waiting {
            // Nothing fits: the list, with whatever the addons gave.
            autoPlaying = false
        }
    }

    /// Ranks the answers so far, and works out what Play best match starts.
    private func rank() {
        ranked = store.kit.rankSources(answers: answers)
        bestPick = store.kit.bestMatchPick(answers: answers, contentId: meta.id, videoId: videoId)
    }

    /// Plays [stream] where Settings says, or asks when there's a choice to make. [reusedAt] is
    /// when the reused link was kept, for that link; [note] is why Best match took it.
    private func select(_ stream: StreamSummary, reusedAt: Int64 = 0, note: String? = nil) {
        playingReusedAt = reusedAt
        playingNote = note
        let installed = ExternalPlayer.installed
        switch SourcePlayerChoice(rawValue: preferred) ?? .ask {
        case .fetch:
            playing = stream
        case .external(let player) where installed.contains(player):
            openExternally(stream, in: player, thenLeave: autoPicked)
        default:
            if installed.isEmpty { playing = stream } else { choosing = stream }
        }
    }

    /// Opens [stream] in another player; [thenLeave] goes back to the title's page once it has
    /// (Play picked it, as the Android TV leaves its sources screen behind an external player).
    private func openExternally(_ stream: StreamSummary, in player: ExternalPlayer, thenLeave: Bool = false) {
        guard let link = stream.url else { return }
        Task {
            // Infuse takes the profile's addon subtitle and the resume point, as Fetch's player would start.
            var subtitle: String?
            var start = 0.0
            if player.takesSubtitleAndPosition {
                start = fromStart ? 0 : store.kit.resumePoint(videoId: videoId).seconds
                let session = store.kit.subtitleSession(deviceLanguage: PlayerExtrasModel.deviceLanguage)
                let found = (try? await store.kit.loadAddonSubtitles(contentId: meta.id, videoId: videoId, session: session)) ?? []
                subtitle = session.decide(fileTracks: [], audioLanguage: nil, addons: found, addonsLoaded: true).addon?.url
            }
            if await player.open(link, subtitle: subtitle, startSeconds: start) {
                // Another player doesn't ask "Prefer this next time?": the next one here mustn't either.
                _ = store.kit.takePreferenceSuggestions()
                if thenLeave { dismiss() }
            } else {
                openFailed = tr("%@ didn't open this source.", player.name)
            }
        }
    }
}

extension SourcesView {
    private func sourceRow(_ item: RankedSource) -> some View {
        let stream = item.source
        let showLogo = badges?.showAddonLogo ?? true
        let onTop = badges?.badgesOnTop ?? false
        let strip = SourceBadges(badges: stream.badges, size: (badges?.showFileSize ?? true) ? stream.sizeBadge : nil)
        return Button {
            // Picked over Best match's choice: the player offers "Prefer this next time?".
            store.kit.recordManualPick(source: stream, answers: answers)
            select(stream)
        } label: {
            HStack(alignment: .center, spacing: 24) {
                VStack(alignment: .leading, spacing: 6) {
                    if onTop { strip }
                    HStack(spacing: 12) {
                        Text(stream.name).font(.headline)
                        // As on the Android TV app, the addon switch hides its name with its logo.
                        if showLogo {
                            Text(stream.addonName).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    SourceChips(chips: stream.chips)
                    if !stream.detail.isEmpty {
                        Text(stream.detail).font(.caption).foregroundStyle(.secondary).lineLimit(3)
                    }
                    if let ruledOut = item.ruledOut {
                        Text(tr("Not auto-played: %@", tr(ruledOut))).font(.caption2).foregroundStyle(.secondary)
                    }
                    if let reason = stream.unplayableReason {
                        Text(tr(reason)).font(.caption2).foregroundStyle(.orange)
                    }
                    if !onTop { strip }
                }
                Spacer(minLength: 0)
                if showLogo, let logo = stream.addonLogo, let url = URL(string: logo) {
                    AsyncImage(url: url) { image in
                        image.resizable().scaledToFit()
                    } placeholder: {
                        Color.clear
                    }
                    .frame(width: 56, height: 56)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .accessibilityLabel(stream.addonName)
                }
            }
        }
        .disabled(stream.url == nil)
        // Rules that teach Best match from this source, as on the Android TV's long-press menu.
        .contextMenu {
            ForEach(store.kit.sourceRules(source: stream), id: \.kind) { rule in
                Button(ruleLabel(rule)) { Task { await add(rule) } }
            }
        }
    }

    private func ruleLabel(_ rule: SourceRuleSummary) -> String {
        rule.kind == "prefer_addon"
            ? tr("Prefer %@", rule.value)
            : tr("Never play %@ releases", rule.value)
    }

    /// Saves [rule] in the profile's Stream Selection rules on the website and ranks again with it.
    private func add(_ rule: SourceRuleSummary) async {
        defer { ruleNotices += 1 }
        do {
            if try await store.kit.saveSourceRule(rule) {
                rank()
                ruleNotice = rule.kind == "prefer_addon"
                    ? tr("Best match will prefer: %@", rule.value)
                    : tr("Best match will skip %@ releases", rule.value)
            } else {
                ruleNotice = tr("Couldn’t save. Try again.")
            }
        } catch {
            ruleNotice = tr("Couldn’t save. Try again.")
        }
    }
}

/// What a source's release name says ("4K", "DV P8", "HEVC", "DD+ Atmos", "18.2 GB", "Cached"), as on the other apps.
private struct SourceChips: View {
    let chips: [String]

    var body: some View {
        if !chips.isEmpty {
            HStack(spacing: 8) {
                ForEach(Array(chips.enumerated()), id: \.offset) { _, chip in
                    Text(chip)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(chip == "Cached" ? Color.green.opacity(0.35) : Color.white.opacity(0.15), in: Capsule())
                }
            }
        }
    }
}

/// A source's badge-pack images and its "SIZE 4.2 GB" chip, drawn as the Android TV app's
/// StreamBadgeChips: each image on its pack's fill and outline, the size chip last.
private struct SourceBadges: View {
    let badges: [BadgeSummary]
    let size: String?

    var body: some View {
        if !badges.isEmpty || size != nil {
            // One line, cut off at the edge as on the Android TV app, however many packs match.
            HStack(spacing: 8) {
                ForEach(Array(badges.enumerated()), id: \.offset) { _, badge in
                    BadgeImage(badge: badge)
                }
                if let size {
                    Text(size)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .background(Color.black, in: RoundedRectangle(cornerRadius: 6))
                }
            }
            .fixedSize(horizontal: true, vertical: false)
            .frame(maxWidth: .infinity, alignment: .leading)
            .clipped()
        }
    }
}

private struct BadgeImage: View {
    let badge: BadgeSummary

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 6)
        AsyncImage(url: URL(string: badge.imageURL)) { image in
            image.resizable().scaledToFit()
        } placeholder: {
            Color.clear
        }
        .frame(minWidth: 50, maxWidth: 138)
        .frame(height: 24)
        .padding(.horizontal, 4)
        .padding(.vertical, 3)
        .background(Color(argbHex: badge.fillColor) ?? .clear, in: shape)
        .overlay {
            if let border = Color(argbHex: badge.borderColor) {
                shape.strokeBorder(border, lineWidth: 1)
            }
        }
        .accessibilityLabel(badge.name)
    }
}

extension Color {
    /// `AARRGGBB` hex, as the kit gives badge colours; nil for nil.
    init?(argbHex: String?) {
        guard let argbHex, argbHex.count == 8, let value = UInt32(argbHex, radix: 16) else { return nil }
        self.init(
            .sRGB,
            red: Double((value >> 16) & 0xFF) / 255,
            green: Double((value >> 8) & 0xFF) / 255,
            blue: Double(value & 0xFF) / 255,
            opacity: Double((value >> 24) & 0xFF) / 255
        )
    }
}

extension StreamSummary: Identifiable {}
