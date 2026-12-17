import FetchShared
import SwiftUI

/// Upcoming episodes of the series the profile follows, by the day they air, as on the Android
/// TV's Calendar: from the Fetch website, the days ahead first (14 to 90 of them), then what aired
/// in the past week, which can be marked watched from here. A row opens the title.
struct CalendarView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var path = NavigationPath()
    @State private var range = 30
    @State private var days: [CalendarDaySummary] = []
    @State private var loading = false
    @State private var error: String?
    /// Marks made here since the calendar was read, by entry key.
    @State private var marks: [String: Bool] = [:]
    @State private var saving: Set<String> = []
    @State private var markFailed = false

    private static let ranges = [14, 30, 60, 90]

    var body: some View {
        NavigationStack(path: $path) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 28) {
                    Text("Calendar").font(.title2).bold()
                    HStack(spacing: 24) {
                        ForEach(Self.ranges, id: \.self) { count in
                            Button {
                                range = count
                            } label: {
                                Text(verbatim: Self.rangeLabel(count)).fontWeight(count == range ? .bold : .regular)
                            }
                        }
                    }
                    if markFailed {
                        Text("Couldn't save that watched mark. Try again.").foregroundStyle(.orange)
                    }
                    content
                }
                .padding(.horizontal, 64)
                .padding(.vertical, 40)
            }
            .fetchRoutes($path)
        }
        .task(id: "\(range)-\(store.currentSlot)-\(store.isPaired)-\(store.addonsVersion)") { await load() }
    }

    @ViewBuilder
    private var content: some View {
        let ahead = days.filter { $0.kind != "past" }
        let past = days.filter { $0.kind == "past" }
        if loading && days.isEmpty {
            Text("Loading…").foregroundStyle(.secondary).padding(.vertical, 40)
        } else if let error {
            MessageView(message: error) { Task { await load() } }
        } else {
            if ahead.isEmpty {
                MessageView(message: "The calendar only tracks series you have already started watching.")
            }
            ForEach(ahead, id: \.headingId) { day in dayView(day) }
            if !past.isEmpty {
                Text("Recently aired").font(.title3).bold().padding(.top, 32)
                ForEach(past, id: \.headingId) { day in dayView(day) }
            }
        }
    }

    private func dayView(_ day: CalendarDaySummary) -> some View {
        // What has aired (today or before) can be marked watched; the row itself opens the title.
        let aired = day.kind == "past" || day.kind == "today"
        return VStack(alignment: .leading, spacing: 16) {
            Text(verbatim: heading(day)).font(.headline).padding(.top, 12)
            ForEach(day.entries, id: \.key) { entry in
                HStack(spacing: 24) {
                    NavigationLink(value: Route.detail(type: entry.isMovie ? "movie" : "series", id: entry.seriesId, name: entry.seriesName)) {
                        CalendarRow(entry: entry, watched: watched(entry), showWatched: day.kind == "past")
                    }
                    .buttonStyle(.card)
                    if aired {
                        let isWatched = watched(entry)
                        Button {
                            Task { await toggle(entry) }
                        } label: {
                            Label(isWatched ? "Mark unwatched" : "Mark watched", systemImage: isWatched ? "checkmark.circle.fill" : "circle")
                        }
                        .disabled(saving.contains(entry.key))
                    }
                }
            }
        }
    }

    private func watched(_ entry: CalendarEntrySummary) -> Bool { marks[entry.key] ?? entry.watched }

    private func heading(_ day: CalendarDaySummary) -> String {
        guard let date = day.date else { return tr("Date not announced") }
        switch day.kind {
        case "today": return tr("Today")
        case "tomorrow": return tr("Tomorrow")
        default:
            let parser = DateFormatter()
            parser.calendar = Calendar(identifier: .gregorian)
            parser.locale = Locale(identifier: "en_US_POSIX")
            parser.dateFormat = "yyyy-MM-dd"
            guard let parsed = parser.date(from: date) else { return date }
            // Weekday, day and month in the language's own order, without the year.
            let formatter = DateFormatter()
            formatter.setLocalizedDateFormatFromTemplate("EEEEMMMMd")
            return formatter.string(from: parsed)
        }
    }

    /// "14 days", in the Apple TV's language.
    private static func rangeLabel(_ days: Int) -> String {
        let formatter = DateComponentsFormatter()
        formatter.unitsStyle = .full
        formatter.allowedUnits = [.day]
        return formatter.string(from: DateComponents(day: days)) ?? "\(days)"
    }

    private func load() async {
        loading = true
        defer { loading = false }
        do {
            days = try await store.kit.loadCalendar(days: range)
            marks = [:]
            error = nil
        } catch {
            days = []
            self.error = error.localizedDescription
        }
    }

    private func toggle(_ entry: CalendarEntrySummary) async {
        let target = !watched(entry)
        saving.insert(entry.key)
        marks[entry.key] = target
        defer { saving.remove(entry.key) }
        let saved = (try? await store.kit.markCalendarEntry(entry, watched: target)) ?? false
        if saved {
            store.refreshProgress()
        } else {
            marks[entry.key] = !target
        }
        markFailed = !saved
    }
}

/// A calendar entry: its picture, the series and episode, when it airs and any badge.
private struct CalendarRow: View {
    let entry: CalendarEntrySummary
    let watched: Bool
    let showWatched: Bool

    var body: some View {
        HStack(alignment: .top, spacing: 24) {
            if let wide = entry.wide {
                RemoteImage(url: wide, placeholder: entry.seriesName).frame(width: 256, height: 144).clipped()
            } else {
                RemoteImage(url: entry.poster, placeholder: entry.seriesName).frame(width: 96, height: 144).clipped()
            }
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 12) {
                    Text(verbatim: entry.seriesName).font(.headline).lineLimit(1)
                    if let badge = badge {
                        Text(badge).font(.caption).bold()
                            .padding(.horizontal, 10).padding(.vertical, 4)
                            .background(Color.accentColor.opacity(0.35), in: Capsule())
                    }
                }
                Text(verbatim: subtitle).font(.callout).foregroundStyle(.secondary).lineLimit(1)
                if let time {
                    Text(verbatim: time).font(.caption).foregroundStyle(.secondary)
                }
                if showWatched {
                    Text(watched ? "Watched" : "Not watched yet").font(.caption).foregroundStyle(.secondary)
                }
            }
            .frame(width: 900, alignment: .leading)
        }
        .padding(16)
    }

    private var subtitle: String {
        if entry.isMovie { return tr("Movie") }
        let code = "S\(entry.season):E\(entry.episode)"
        guard let name = entry.episodeName else { return code }
        return "\(code) — \(name)"
    }

    private var time: String? {
        guard entry.airsAt > 0 else { return nil }
        let formatter = DateFormatter()
        formatter.dateStyle = .none
        formatter.timeStyle = .short
        return formatter.string(from: Date(timeIntervalSince1970: Double(entry.airsAt) / 1000))
    }

    private var badge: LocalizedStringKey? {
        switch entry.badge {
        case "premiere": return "Premiere"
        case "season_finale": return "Season finale"
        case "series_finale": return "Series finale"
        case "mid_season_finale": return "Mid-season finale"
        default: return nil
        }
    }
}

private extension CalendarDaySummary {
    var headingId: String { "\(date ?? "undated")-\(kind)" }
}
