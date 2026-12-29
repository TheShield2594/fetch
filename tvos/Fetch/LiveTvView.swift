import FetchShared
import SwiftUI

/// The Live TV tab, as the Android TV's guide: the live channels of the profile's addons (their
/// `tv` catalogs) and of its media servers, one source at a time, narrowed by the catalog's
/// genres or to the profile's favourites, each with its programmes across the time shown.
/// Selecting a channel lists its sources, a programme says what it is; hold OK on either to make
/// the channel a favourite. A channel can also be asked for by number or searched for, and the
/// last one watched is one press away, or plays as the tab opens ("Start on the last channel"). Playing a channel isn't watching a title: it leaves no resume point and
/// isn't scrobbled.
struct LiveTvView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var sources: [LiveTvSourceSummary] = []
    @State private var sourceKey = ""
    @State private var filter = LiveFilter.all
    @State private var channels: [LiveChannelSummary] = []
    @State private var widened = false
    @State private var favourites: Set<String> = []
    @State private var recordings: [LiveRecordingSummary] = []
    @State private var loading = false
    @State private var error: String?
    /// The numbers the channels show, by channel key.
    @State private var numbers: [String: String] = [:]
    /// Where the time shown starts, in epoch milliseconds: on a half hour, never one gone by.
    @State private var windowStart = GuideWindow.slot(of: Date())
    /// The programme whose details are open.
    @State private var showing: LiveProgrammeChoice?
    @State private var enteringNumber = false
    /// The channel to play once the details or the number pad has closed.
    @State private var pending: LiveChannelSummary?
    /// What the guide is searched for; empty shows every channel.
    @State private var query = ""
    @State private var searching = false
    /// The channels [query] finds, by key; nil until they're looked up.
    @State private var found: Set<String>?
    /// The channel to play once the guide has loaded ("Start on the last channel").
    @State private var startOn: LiveChannelSummary?
    /// Goes up when a reminder is set or taken out, so the guide draws its bells again.
    @State private var remindersVersion = 0

    /// What the guide lists: every channel, the favourites, or one of the catalog's genres.
    enum LiveFilter: Hashable {
        case all
        case favourites
        case genre(String)
    }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                VStack(alignment: .leading, spacing: 30) {
                    if sources.isEmpty {
                        Text("No live channels yet")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity)
                            .padding(60)
                    } else {
                        pickers
                        if widened, case .genre(let name) = filter {
                            Text(tr("Nothing in %@ right now, so every channel is shown.", name))
                                .foregroundStyle(.secondary)
                        }
                        channelList
                        if !recordings.isEmpty {
                            recordingsRow
                        }
                    }
                }
                .padding(.horizontal, 64)
                .padding(.vertical, 30)
            }
            .navigationTitle("Live TV")
            .fetchRoutes($path)
        }
        .task(id: "\(store.addonsVersion)-\(store.liveTvServersVersion)-\(store.currentSlot)") {
            start()
            // A server that fails just has no recordings here.
            recordings = (try? await store.kit.loadLiveTvRecordings()) ?? []
        }
        .fullScreenCover(item: $showing, onDismiss: playPending) { choice in
            LiveProgrammeView(
                choice: choice,
                favourite: favourites.contains(choice.channel.key),
                watch: {
                    pending = choice.channel
                    showing = nil
                },
                toggleFavourite: { toggle(choice.channel) },
                remindersChanged: { remindersVersion += 1 }
            )
        }
        .fullScreenCover(isPresented: $searching) {
            LiveGuideSearch(query: query) { text in
                query = text
                searching = false
            }
        }
        .task(id: searchKey) { await search() }
        .fullScreenCover(isPresented: $enteringNumber, onDismiss: playPending) {
            LiveNumberEntry(find: { store.kit.liveChannelByNumber(channels: channels, entry: $0) }) { channel in
                pending = channel
                enteringNumber = false
            }
        }
        // The time shown moves on with the clock.
        .task {
            while !Task.isCancelled {
                windowStart = max(windowStart, GuideWindow.slot(of: Date()))
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        }
        // An addon sync can change a source's channels while its key and filter stay the same.
        .task(id: "\(sourceKey)-\(filter)-\(store.addonsVersion)") { await load() }
    }

    /// The source (when there is more than one) and the filter.
    @ViewBuilder
    private var pickers: some View {
        HStack(spacing: 40) {
            if sources.count > 1 {
                Picker("Source", selection: Binding(get: { sourceKey }, set: pick(source:))) {
                    ForEach(sources, id: \.key) { source in
                        Text(verbatim: source.label).tag(source.key)
                    }
                }
                .pickerStyle(.menu)
            }
            Picker("Genre", selection: Binding(get: { filter }, set: pick(filter:))) {
                if source?.genreRequired != true {
                    Text("All").tag(LiveFilter.all)
                }
                Text("Favourites").tag(LiveFilter.favourites)
                ForEach(source?.genres ?? [], id: \.self) { name in
                    Text(verbatim: name).tag(LiveFilter.genre(name))
                }
            }
            .pickerStyle(.menu)
            Spacer()
            if let last = store.lastLiveChannel(besides: nil) {
                Button {
                    play(last.channel, from: last.lineup)
                } label: {
                    Label(tr("Last channel") + " · " + last.channel.name, systemImage: "arrow.uturn.backward").lineLimit(1)
                }
            }
            if !channels.isEmpty || !query.isEmpty {
                Button {
                    searching = true
                } label: {
                    Label(query.isEmpty ? tr("Search") : tr("Search: %@", query), systemImage: "magnifyingglass").lineLimit(1)
                }
            }
            if !query.isEmpty {
                Button("Clear search") { query = "" }
            }
            if !channels.isEmpty {
                Button {
                    enteringNumber = true
                } label: {
                    Label("Channel number", systemImage: "number")
                }
            }
        }
    }

    @ViewBuilder
    private var channelList: some View {
        let listed = filter == .favourites ? channels.filter { favourites.contains($0.key) } : channels
        let shown = query.isEmpty ? listed : listed.filter { found?.contains($0.key) == true }
        if loading && channels.isEmpty {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        } else if let error {
            VStack(spacing: 12) {
                Text("Couldn’t load the channels").font(.title3)
                MessageView(message: error) { Task { await load() } }
            }
            .frame(maxWidth: .infinity)
        } else if !query.isEmpty, found == nil {
            ProgressView().frame(maxWidth: .infinity).padding(60)
        } else if !query.isEmpty, shown.isEmpty {
            VStack(spacing: 12) {
                Text(tr("Nothing found for “%@”", query)).font(.title3)
                Text("Fetch looked through the channel names and the guide loaded so far.").foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(60)
        } else if shown.isEmpty {
            Text(filter == .favourites ? tr("No favourites yet. Hold OK on a channel to add it.") : tr("This source has no channels right now."))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(60)
        } else {
            LazyVStack(alignment: .leading, spacing: 12, pinnedViews: .sectionHeaders) {
                Section {
                    ForEach(shown, id: \.key) { channel in
                        LiveGuideRow(
                            channel: channel,
                            number: numbers[channel.key],
                            favourite: favourites.contains(channel.key),
                            windowStart: windowStart,
                            remindersVersion: remindersVersion,
                            play: { play(channel) },
                            choose: { choose(channel) },
                            open: { showing = LiveProgrammeChoice(channel: channel, programme: $0) },
                            move: { windowStart = GuideWindow.moved(windowStart, slots: $0) },
                            toggleFavourite: { toggle(channel) }
                        )
                    }
                } header: {
                    LiveGuideTimes(windowStart: windowStart)
                }
            }
        }
    }

    /// The servers' finished recordings, as the Android TV lists them under its guide.
    private var recordingsRow: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Recordings").font(.title3.bold())
            ScrollView(.horizontal) {
                LazyHStack(spacing: 40) {
                    ForEach(recordings, id: \.id) { recording in
                        Button {
                            guard let meta = store.kit.liveRecordingPage(id: recording.id) else { return }
                            path.append(Route.sources(meta, videoId: recording.id, title: recording.name))
                        } label: {
                            VStack(alignment: .leading, spacing: 8) {
                                AsyncImage(url: recording.image.flatMap(URL.init(string:))) { image in
                                    image.resizable().scaledToFill()
                                } placeholder: {
                                    Image(systemName: "tv").font(.title).foregroundStyle(.secondary)
                                }
                                .frame(width: 400, height: 225)
                                .clipped()
                                Text(verbatim: recording.name).font(.headline).lineLimit(1)
                                Text(verbatim: recording.sourceLabel).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                            }
                            .frame(width: 400)
                        }
                        .buttonStyle(.card)
                    }
                }
                .padding(.vertical, 20)
            }
        }
    }

    /// What a search is of: another query or other channels look again.
    private var searchKey: String {
        let first: String = channels.first?.key ?? ""
        return "\(query)-\(sourceKey)-\(channels.count)-\(first)"
    }

    private var source: LiveTvSourceSummary? { sources.first { $0.key == sourceKey } }

    private func start() {
        sources = store.kit.liveTvSources()
        favourites = Set(store.kit.liveTvFavourites())
        // Once for each profile while the app runs: Back from the channel is the guide.
        if store.liveTvOpenedSlot != store.currentSlot {
            store.liveTvOpenedSlot = store.currentSlot
            startOn = path.isEmpty ? store.kit.liveChannelToStartOn() : nil
        }
        if let startOn, let own = sources.first(where: { startOn.key.hasPrefix($0.key + "|") }), own.key != sourceKey {
            pick(source: own.key)
        } else if source == nil {
            let last = store.kit.liveTvLastSource()
            pick(source: (sources.first { $0.key == last } ?? sources.first)?.key ?? "")
        }
    }

    /// Plays the last channel once its source's channels are listed (or couldn't be), to step through.
    private func startOnLastChannel() {
        guard let channel = startOn else { return }
        startOn = nil
        guard path.isEmpty, store.tab == .liveTv else { return }
        play(channel, from: channels.contains { $0.key == channel.key } ? channels : [channel])
    }

    /// Looks [query] up in the channels' names and their guide, and moves the time shown to a
    /// programme it finds later on.
    private func search() async {
        found = nil
        guard !query.isEmpty, !channels.isEmpty else { return }
        let asked = query
        let result = try? await store.kit.findInLiveGuide(channels, query: asked, windowStart: windowStart, widthMs: GuideWindow.widthMs)
        guard !Task.isCancelled, asked == query else { return }
        found = Set((result?.channels ?? []).map(\.key))
        if let start = result?.windowStart { windowStart = GuideWindow.moved(start.ms, slots: 0) }
    }

    /// A source opens on the genre last picked for it, as on the Android TV.
    private func pick(source key: String) {
        if !key.isEmpty, key != sourceKey, !sourceKey.isEmpty { _ = store.kit.setLiveTvLastSource(sourceKey: key) }
        sourceKey = key
        let saved = store.kit.liveTvGenre(sourceKey: key)
        let option = sources.first { $0.key == key }
        if let saved, option?.genres.contains(saved) == true {
            filter = .genre(saved)
        } else if option?.genreRequired == true, let first = option?.genres.first {
            filter = .genre(first)
        } else {
            filter = .all
        }
    }

    private func pick(filter chosen: LiveFilter) {
        filter = chosen
        switch chosen {
        case .genre(let name): _ = store.kit.setLiveTvGenre(sourceKey: sourceKey, genre: name)
        case .all: _ = store.kit.setLiveTvGenre(sourceKey: sourceKey, genre: nil)
        case .favourites: break
        }
    }

    private func load() async {
        guard !sourceKey.isEmpty else {
            channels = []
            return
        }
        let key = sourceKey
        let chosen = filter
        var genre: String?
        if case .genre(let name) = chosen { genre = name }
        loading = true
        error = nil
        defer { loading = false }
        do {
            // Favourites are looked for in every genre a source needs, not only its first.
            let list: LiveChannelList
            if chosen == .favourites {
                list = try await store.kit.loadLiveTvFavourites(sourceKey: key)
            } else {
                list = try await store.kit.loadLiveTvChannels(sourceKey: key, genre: genre)
            }
            guard key == sourceKey else { return }
            channels = list.channels
            numbers = store.kit.liveChannelNumbers(channels: list.channels)
            widened = list.genreWidened
            startOnLastChannel()
        } catch is CancellationError {
            return
        } catch {
            channels = []
            self.error = error.localizedDescription
            startOnLastChannel()
        }
    }

    /// [lineup] is what the player steps through with left and right, as the Android TV's: the
    /// guide's channels, unless [channel] was played from others (Last channel).
    private func play(_ channel: LiveChannelSummary, from lineup: [LiveChannelSummary]? = nil) {
        guard let meta = store.kit.liveChannelPage(channelKey: channel.key) else { return }
        store.liveLineup = lineup ?? channels
        path.append(Route.sources(meta, videoId: channel.videoId, title: channel.name))
    }

    /// "Play manually": the channel's sources to pick from.
    private func choose(_ channel: LiveChannelSummary) {
        guard let meta = store.kit.liveChannelPage(channelKey: channel.key) else { return }
        store.liveLineup = channels
        path.append(Route.channelSources(meta, videoId: channel.videoId, title: channel.name))
    }

    private func playPending() {
        guard let channel = pending else { return }
        pending = nil
        play(channel)
    }

    private func toggle(_ channel: LiveChannelSummary) {
        if store.kit.toggleLiveTvFavourite(channelKey: channel.key) {
            favourites = Set(store.kit.liveTvFavourites())
        }
    }
}

/// A programme picked in the guide, with its channel.
struct LiveProgrammeChoice: Identifiable {
    let channel: LiveChannelSummary
    let programme: LiveProgrammeSummary
    var id: String { "\(channel.key)|\(programme.startMs)" }
}

/// The two hours the guide shows, in half-hour slots: from the one now is in, up to a day ahead.
enum GuideWindow {
    static let slotMs: Int64 = 30 * 60 * 1000
    static let slots = 4
    static let widthMs = slotMs * Int64(slots)
    private static let aheadMs: Int64 = 24 * 60 * 60 * 1000

    static let channelWidth: CGFloat = 340
    static let timelineWidth: CGFloat = 1320
    static let arrowWidth: CGFloat = 48
    static let gap: CGFloat = 8
    /// At the usual text size; `LiveGuideRow` grows it with larger text.
    static let rowHeight: CGFloat = 104

    static func ms(_ date: Date) -> Int64 { Int64(date.timeIntervalSince1970 * 1000) }
    static func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }

    /// The half hour [date] is in.
    static func slot(of date: Date) -> Int64 {
        let now = ms(date)
        return now - now % slotMs
    }

    /// [start] moved by [slots] half hours, never before now or more than a day ahead.
    static func moved(_ start: Int64, slots: Int) -> Int64 {
        let first = slot(of: Date())
        return min(max(start + Int64(slots) * slotMs, first), first + aheadMs - widthMs)
    }

    /// The width [length] milliseconds take.
    static func width(_ length: Int64) -> CGFloat { timelineWidth * CGFloat(length) / CGFloat(widthMs) }

    static func times(_ programme: LiveProgrammeSummary) -> String {
        times(from: programme.startMs, to: programme.endMs)
    }

    static func times(from start: Int64, to end: Int64) -> String {
        tr("%@–%@", clock.string(from: date(start)), clock.string(from: date(end)))
    }

    static let clock: DateFormatter = {
        let formatter = DateFormatter()
        formatter.timeStyle = .short
        formatter.dateStyle = .none
        return formatter
    }()

    static let day: DateFormatter = {
        let formatter = DateFormatter()
        formatter.setLocalizedDateFormatFromTemplate("EEEE")
        return formatter
    }()

    /// A piece of a row: a programme as wide as the part of it in the window, or the time between two.
    struct Piece: Identifiable {
        let id: Int64
        let programme: LiveProgrammeSummary?
        let width: CGFloat
    }

    /// The [programmes] in the window from [start], with the gaps between them; empty when none is in it.
    static func pieces(_ programmes: [LiveProgrammeSummary], from start: Int64) -> [Piece] {
        let end = start + widthMs
        var at = start
        var pieces: [Piece] = []
        for programme in programmes.sorted(by: { $0.startMs < $1.startMs }) {
            // One that overlaps the last starts where that ends.
            let from = max(programme.startMs, at)
            let to = min(programme.endMs, end)
            guard to > from else { continue }
            if from > at { pieces.append(Piece(id: at, programme: nil, width: width(from - at))) }
            pieces.append(Piece(id: from, programme: programme, width: width(to - from)))
            at = to
        }
        return pieces
    }
}

/// The half hours over the guide's rows, with the day when it isn't today.
private struct LiveGuideTimes: View {
    let windowStart: Int64

    var body: some View {
        HStack(spacing: GuideWindow.gap) {
            Text(verbatim: dayLabel)
                .foregroundStyle(.secondary)
                .frame(width: GuideWindow.channelWidth, alignment: .leading)
            Color.clear.frame(width: GuideWindow.arrowWidth, height: 1)
            HStack(spacing: 0) {
                ForEach(0..<GuideWindow.slots, id: \.self) { slot in
                    Text(verbatim: GuideWindow.clock.string(from: GuideWindow.date(windowStart + Int64(slot) * GuideWindow.slotMs)))
                        .frame(width: GuideWindow.width(GuideWindow.slotMs), alignment: .leading)
                }
            }
        }
        .font(.callout)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.regularMaterial)
    }

    private var dayLabel: String {
        let date = GuideWindow.date(windowStart)
        return Calendar.current.isDateInToday(date) ? tr("Today") : GuideWindow.day.string(from: date)
    }
}

/// One channel's row: the channel, then its programmes across the window. The arrows at the ends
/// of the row show an hour earlier or later in every row, so the time moves from wherever focus is.
private struct LiveGuideRow: View {
    let channel: LiveChannelSummary
    let number: String?
    let favourite: Bool
    let windowStart: Int64
    /// Moves on when a reminder is set or taken out.
    let remindersVersion: Int
    let play: () -> Void
    let choose: () -> Void
    let open: (LiveProgrammeSummary) -> Void
    /// Moves the window by that many half hours.
    let move: (Int) -> Void
    let toggleFavourite: () -> Void
    @EnvironmentObject private var store: AddonStore
    @State private var programmes: [LiveProgrammeSummary] = []
    /// The time what's on is worked out for, moved on each minute even when a read fails.
    @State private var clockNow = Date()
    @ScaledMetric(relativeTo: .caption) private var rowHeight: CGFloat = GuideWindow.rowHeight

    var body: some View {
        HStack(spacing: GuideWindow.gap) {
            channelCell
            arrow("chevron.left", label: tr("Earlier"), slots: -2)
                .disabled(windowStart <= GuideWindow.slot(of: clockNow))
            timeline
                .frame(width: GuideWindow.timelineWidth, alignment: .leading)
            arrow("chevron.right", label: tr("Later"), slots: 2)
        }
        .frame(height: rowHeight)
        // Read again every minute while the row shows, so what's on moves with the clock; the
        // kit keeps a channel's guide for half an hour, so this rarely asks the addon.
        .task(id: channel.key) {
            while !Task.isCancelled {
                if let loaded = try? await store.kit.loadLiveTvProgrammes(channelKey: channel.key) {
                    programmes = loaded
                }
                clockNow = Date()
                try? await Task.sleep(nanoseconds: 60_000_000_000)
            }
        }
    }

    private var channelCell: some View {
        Button(action: play) {
            HStack(spacing: 16) {
                AsyncImage(url: channel.logo.flatMap(URL.init(string:))) { image in
                    image.resizable().scaledToFit()
                } placeholder: {
                    Image(systemName: "tv").foregroundStyle(.secondary)
                }
                .frame(width: 84, height: 64)
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        if let number, number != channel.name {
                            Text(verbatim: number).foregroundStyle(.secondary)
                        }
                        if favourite {
                            Image(systemName: "star.fill").foregroundStyle(.yellow)
                        }
                    }
                    .font(.caption2)
                    Text(verbatim: channel.name).font(.caption).bold().lineLimit(2)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .frame(width: GuideWindow.channelWidth, height: rowHeight)
        }
        .buttonStyle(.card)
        .contextMenu {
            favouriteButton
            Button("Play manually", action: choose)
        }
    }

    @ViewBuilder
    private var timeline: some View {
        let pieces = GuideWindow.pieces(programmes, from: windowStart)
        if pieces.isEmpty {
            // No guide for this time: the row still plays the channel.
            Button(action: play) {
                Text("No guide")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 16)
                    .frame(width: GuideWindow.timelineWidth, height: rowHeight, alignment: .leading)
            }
            .buttonStyle(.card)
            .contextMenu { favouriteButton }
        } else {
            HStack(spacing: 0) {
                ForEach(pieces) { piece in
                    if let programme = piece.programme {
                        programmeCell(programme, width: max(piece.width - GuideWindow.gap, 12))
                            .padding(.trailing, GuideWindow.gap)
                    } else {
                        Color.clear.frame(width: piece.width, height: 1)
                    }
                }
            }
        }
    }

    private func programmeCell(_ programme: LiveProgrammeSummary, width: CGFloat) -> some View {
        let now = GuideWindow.ms(clockNow)
        let onNow = programme.startMs <= now && now < programme.endMs
        let reminder = remindersVersion >= 0 && store.kit.hasLiveTvReminder(channelKey: channel.key, startMs: programme.startMs)
        return Button { open(programme) } label: {
            VStack(alignment: .leading, spacing: 4) {
                // Too short to read: the details say what it is.
                if width > 70 {
                    HStack(spacing: 8) {
                        if reminder { Image(systemName: "bell.fill").font(.caption2) }
                        Text(verbatim: programme.title).font(.caption).bold(onNow).labelLines()
                    }
                    // Grey is too faint on the accent's tint in most themes.
                    Text(verbatim: GuideWindow.times(programme))
                        .font(.caption2)
                        .foregroundStyle(onNow ? .primary : .secondary)
                        .lineLimit(1)
                }
            }
            .padding(.horizontal, width > 70 ? 16 : 0)
            .frame(width: width, height: rowHeight, alignment: .leading)
            .background(onNow ? Color.accentColor.opacity(0.3) : Color.clear)
        }
        .buttonStyle(.card)
        .accessibilityLabel(Text(verbatim: "\(programme.title), \(GuideWindow.times(programme))"))
        // What the cell shows by its tint and its bell.
        .accessibilityValue(Text(verbatim: [onNow ? tr("Live now") : nil, reminder ? tr("Reminder set") : nil]
                .compactMap { $0 }.joined(separator: ", ")))
        .contextMenu { favouriteButton }
    }

    private func arrow(_ symbol: String, label: String, slots: Int) -> some View {
        Button { move(slots) } label: {
            Image(systemName: symbol)
                .font(.caption)
                .frame(width: GuideWindow.arrowWidth, height: rowHeight)
        }
        .buttonStyle(.card)
        .accessibilityLabel(Text(verbatim: label))
    }

    private var favouriteButton: some View {
        Button(action: toggleFavourite) {
            Label(tr(favourite ? "Remove from favourites" : "Add to favourites"), systemImage: favourite ? "star.slash" : "star")
        }
    }
}

/// A programme's details, as the Android TV's: its picture, when it's on, what it's about, and
/// its channel to watch now or keep as a favourite.
private struct LiveProgrammeView: View {
    let choice: LiveProgrammeChoice
    let favourite: Bool
    let watch: () -> Void
    let toggleFavourite: () -> Void
    let remindersChanged: () -> Void
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var reminder = false

    var body: some View {
        let programme = choice.programme
        let start = GuideWindow.date(programme.startMs)
        let day = Calendar.current.isDateInToday(start) ? nil : GuideWindow.day.string(from: start)
        HStack(alignment: .top, spacing: 60) {
            // The picture, else the channel's logo, whole.
            AsyncImage(url: (programme.image ?? choice.channel.logo).flatMap(URL.init(string:))) { image in
                image.resizable().aspectRatio(contentMode: programme.image == nil ? .fit : .fill)
            } placeholder: {
                Image(systemName: "tv").font(.largeTitle).foregroundStyle(.secondary)
            }
            .frame(width: 640, height: 360)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            VStack(alignment: .leading, spacing: 24) {
                Text(verbatim: programme.title).font(.title2.bold())
                Text(verbatim: [choice.channel.name, day, GuideWindow.times(programme)].compactMap { $0 }.joined(separator: " · "))
                    .foregroundStyle(.secondary)
                if start > Date() {
                    Text("This hasn’t started yet. The channel plays what’s on now.").foregroundStyle(.secondary)
                }
                if let overview = programme.overview, !overview.isEmpty {
                    Text(verbatim: overview).lineLimit(10)
                }
                if start > Date() {
                    // The prompt shows on this Apple TV while Fetch is open.
                    Button {
                        if store.kit.toggleLiveTvReminder(channelKey: choice.channel.key, programme: programme) {
                            reminder.toggle()
                            remindersChanged()
                        }
                    } label: {
                        Label(tr(reminder ? "Remove reminder" : "Remind me when it starts"), systemImage: reminder ? "bell.slash" : "bell")
                    }
                }
                Button(tr("Watch %@ now", choice.channel.name), action: watch)
                Button(action: toggleFavourite) {
                    Label(tr(favourite ? "Remove from favourites" : "Add to favourites"), systemImage: favourite ? "star.slash" : "star")
                }
                Button("Back") { dismiss() }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(100)
        .onAppear { reminder = store.kit.hasLiveTvReminder(channelKey: choice.channel.key, startMs: programme.startMs) }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(.regularMaterial)
    }
}

/// What to search the guide for; an empty search shows every channel again.
private struct LiveGuideSearch: View {
    let onSearch: (String) -> Void
    @State private var text: String
    @Environment(\.dismiss) private var dismiss

    init(query: String, onSearch: @escaping (String) -> Void) {
        self.onSearch = onSearch
        _text = State(initialValue: query)
    }

    var body: some View {
        VStack(spacing: 40) {
            Text("Search the guide").font(.title2.bold())
            Text("A channel, its number or a programme. Leave it empty to show every channel.").foregroundStyle(.secondary)
            TextField(tr("Search"), text: $text)
                .autocorrectionDisabled()
                .frame(width: 900)
                .onSubmit { onSearch(text.trimmingCharacters(in: .whitespacesAndNewlines)) }
            HStack(spacing: 30) {
                Button("Search") { onSearch(text.trimmingCharacters(in: .whitespacesAndNewlines)) }
                Button("Cancel") { dismiss() }
            }
        }
        .padding(60)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.regularMaterial)
    }
}

/// A channel by its number, on a pad, as the remote has no digits: it says which channel the
/// number means as it's typed.
private struct LiveNumberEntry: View {
    let find: (String) -> LiveChannelSummary?
    let onWatch: (LiveChannelSummary) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var entry = ""

    private let keys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK"]

    var body: some View {
        let channel = entry.isEmpty ? nil : find(entry)
        VStack(spacing: 40) {
            Text(verbatim: entry.isEmpty ? tr("Channel number") : tr("Channel %@", entry)).font(.title2.bold())
            Text(verbatim: channel?.name ?? (entry.isEmpty ? " " : tr("No channel %@", entry)))
                .foregroundStyle(.secondary)
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(160), spacing: 30), count: 3), spacing: 30) {
                ForEach(keys, id: \.self) { key in
                    Button {
                        press(key, channel: channel)
                    } label: {
                        Text(key == "OK" ? tr("OK") : key).font(.title2).frame(width: 120, height: 70)
                    }
                    .disabled(key == "OK" && channel == nil)
                }
            }
            Button("Cancel") { dismiss() }
        }
        .padding(60)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.regularMaterial)
    }

    private func press(_ key: String, channel: LiveChannelSummary?) {
        switch key {
        case "⌫": if !entry.isEmpty { entry.removeLast() }
        case "OK": if let channel { onWatch(channel) }
        default: if entry.count < 5 { entry.append(key) }
        }
    }
}

/// Home's Live now row (the Android TV's `builtin_live_now`): the games being played now on the
/// profile's channels, each with its picture (or the channel's logo), league, and how far on it is.
struct LiveNowRow: View {
    let now: LiveNowSummary
    let open: (LiveSportsSummary) -> Void
    /// Narrows the row to a league, by its short name; nil for all.
    let pick: (String?) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            PosterRow(title: tr("Live now"), items: now.games) { game in
                LiveNowCard(game: game) { open(game) }
            }
            if !now.leagues.isEmpty {
                HStack(spacing: 20) {
                    leagueButton(tr("All"), league: nil)
                    ForEach(now.leagues, id: \.self) { league in
                        leagueButton(league, league: league)
                    }
                }
            }
        }
    }

    private func leagueButton(_ title: String, league: String?) -> some View {
        Button { pick(league) } label: {
            Text(verbatim: title).font(.caption).bold(now.league == league)
        }
        .chosen(now.league == league)
    }
}

private struct LiveNowCard: View {
    let game: LiveSportsSummary
    let open: () -> Void

    private static let width: CGFloat = 420

    var body: some View {
        Button(action: open) {
            VStack(alignment: .leading, spacing: 8) {
                AsyncImage(url: (game.image ?? game.channel.logo).flatMap(URL.init(string:))) { image in
                    image.resizable().aspectRatio(contentMode: game.image == nil ? .fit : .fill)
                } placeholder: {
                    Image(systemName: "sportscourt").font(.title).foregroundStyle(.secondary)
                }
                // A logo stays whole, with room round it; a picture fills the card.
                .padding(game.image == nil ? 40 : 0)
                .frame(width: Self.width, height: Self.width * 9 / 16)
                .clipped()
                .overlay(alignment: .topLeading) {
                    if let league = game.league {
                        Text(verbatim: league)
                            .font(.caption2.bold())
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(.regularMaterial, in: Capsule())
                            .padding(12)
                    }
                }
                ProgressView(value: progress)
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: game.title).font(.caption).bold().lineLimit(1)
                    Text(verbatim: game.channel.name + " · " + tr("Ends %@", GuideWindow.clock.string(from: GuideWindow.date(game.endMs))))
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                .padding([.horizontal, .bottom], 14)
            }
            .frame(width: Self.width)
        }
        .buttonStyle(.card)
    }

    private var progress: Double {
        let length = Double(game.endMs - game.startMs)
        guard length > 0 else { return 0 }
        return min(max(Double(GuideWindow.ms(Date()) - game.startMs) / length, 0), 1)
    }
}
