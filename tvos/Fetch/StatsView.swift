import FetchShared
import SwiftUI

/// The profile's watch statistics, as on the Android TV: totals, streaks, badges, the last twelve
/// months, genres, top-rated titles and a year in review. The Fetch website's for a profile it
/// has; for any other, worked out on this Apple TV from the profile's watch history (its Trakt,
/// Simkl or MDBList, or what this Apple TV keeps).
struct StatsView: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.cardMetrics) private var metrics
    @State private var stats: StatsSummary?
    @State private var error: String?
    @State private var loading = false
    @State private var year: Int?
    @State private var review: YearReviewSummary?
    @State private var reviewError: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 48) {
                if let stats {
                    Text(stats.fromWebsite ? tr("From the Fetch website") : tr("From your watch history"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if loading && stats == nil {
                    ProgressView().frame(maxWidth: .infinity).padding(60)
                } else if let error, stats == nil {
                    MessageView(message: error) { Task { await load() } }
                } else if let stats {
                    if stats.isEmpty {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("Nothing watched yet, so there is nothing to count").font(.headline)
                            Text("Every figure here — streaks, genres, badges, your year in review — is built from your watch history.")
                                .foregroundStyle(.secondary)
                        }
                    } else {
                        if !stats.fromWebsite { historyNote(stats) }
                        content(stats)
                    }
                }
            }
            .padding(.horizontal, 64)
        }
        .navigationTitle(tr("Watch statistics"))
        .task(id: "\(store.currentSlot)-\(store.isPaired)") { await load() }
    }

    /// What figures worked out on this Apple TV can and can't count, as the Android TV says it.
    private func historyNote(_ stats: StatsSummary) -> some View {
        var notes = [tr("Built from your watch history. Each movie and episode counts once, on the day you last watched it.")]
        if stats.detailsPartial { notes.append(tr("Genres and ratings cover your 300 most recently watched titles.")) }
        if stats.datesPartial { notes.append(tr("Some of it has no date on this Apple TV, so it counts in the totals but not by day.")) }
        return Text(verbatim: notes.joined(separator: " "))
            .font(.caption)
            .foregroundStyle(.secondary)
    }

    @ViewBuilder
    private func content(_ stats: StatsSummary) -> some View {
        HStack(spacing: 32) {
            tile(tr("Movies"), String(stats.movies))
            tile(tr("Episodes"), String(stats.episodes))
            tile(tr("Current streak"), String(stats.currentStreak))
            tile(tr("Longest streak"), String(stats.longestStreak))
        }
        section(tr("Achievements")) {
            if stats.earned.isEmpty {
                Text("No badges earned yet — keep watching!").foregroundStyle(.secondary)
            } else {
                Text(tr("Earned: %@", stats.earned.map(badgeLabel).joined(separator: ", ")))
            }
            if !stats.upcoming.isEmpty {
                Text(tr("Next: %@", stats.upcoming.map { "\(badgeLabel($0)) (\($0.value)/\($0.threshold))" }.joined(separator: ", ")))
                    .foregroundStyle(.secondary)
            }
        }
        if !stats.monthly.isEmpty {
            section(tr("Monthly activity")) {
                chart(stats.monthly)
                if stats.hasMonthChange {
                    let diff = (stats.monthChange > 0 ? "+" : "") + String(stats.monthChange)
                    Text(tr("%@ vs last month", stats.monthChangePercent >= 0 ? "\(diff) (\(stats.monthChangePercent)%)" : diff))
                        .foregroundStyle(.secondary)
                }
            }
        }
        if !stats.genres.isEmpty {
            section(tr("Top genres")) { genreBars(stats.genres) }
        }
        if !stats.topRated.isEmpty {
            PosterRow(title: tr("Top rated watched"), items: stats.topRated) { title in
                ratedCard(title, outOf: 10)
            }
        }
        section(tr("Year in review")) {
            Picker(tr("Year in review"), selection: Binding(get: { year ?? stats.years.first?.intValue ?? 0 }, set: { chooseYear($0) })) {
                ForEach(stats.years.map(\.intValue), id: \.self) { Text(verbatim: String($0)).tag($0) }
            }
            .pickerStyle(.segmented)
            if let reviewError {
                MessageView(message: reviewError) { Task { await loadReview() } }
            } else if let review {
                yearReview(review)
            } else {
                ProgressView()
            }
        }
    }

    private func tile(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(verbatim: value).font(.system(size: 64, weight: .bold))
            Text(verbatim: label).foregroundStyle(.secondary)
        }
        .padding(28)
        .frame(width: 360, alignment: .leading)
        .background(.quaternary, in: RoundedRectangle(cornerRadius: 20))
        .accessibilityElement(children: .combine)
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 20) {
            Text(verbatim: title).font(.title3)
            content()
        }
    }

    private func badgeLabel(_ badge: StatsBadgeSummary) -> String {
        switch badge.kind {
        case StatsBadgeKinds.shared.MOVIES: "\(badge.threshold) \(tr("Movies"))"
        case StatsBadgeKinds.shared.EPISODES: "\(badge.threshold) \(tr("Episodes"))"
        default: "\(badge.threshold) \(tr("Longest streak"))"
        }
    }

    /// A month's name (0-based [month]): short on the chart, in full for the busiest month.
    private func monthName(_ month: Int32, short: Bool = false) -> String {
        let formatter = DateFormatter()
        let names = (short ? formatter.shortStandaloneMonthSymbols : formatter.standaloneMonthSymbols) ?? []
        return names.indices.contains(Int(month)) ? names[Int(month)] : ""
    }

    /// The last twelve months as bars, films and episodes stacked.
    private func chart(_ months: [MonthSummary]) -> some View {
        let tallest = max(months.map(\.total).max() ?? 0, 1)
        return HStack(alignment: .bottom, spacing: 18) {
            ForEach(Array(months.enumerated()), id: \.offset) { _, month in
                VStack(spacing: 8) {
                    Text(verbatim: String(month.total)).font(.caption2).foregroundStyle(.secondary)
                    VStack(spacing: 0) {
                        Rectangle().fill(Color.accentColor.opacity(0.55))
                            .frame(height: 220 * CGFloat(month.episodes) / CGFloat(tallest))
                        Rectangle().fill(Color.accentColor)
                            .frame(height: 220 * CGFloat(month.movies) / CGFloat(tallest))
                    }
                    .frame(width: 56)
                    Text(verbatim: monthName(month.month, short: true)).font(.caption2)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(monthName(month.month)) \(month.year): \(month.movies) \(tr("Movies")), \(month.episodes) \(tr("Episodes"))")
            }
        }
        .frame(height: 300, alignment: .bottom)
    }

    private func genreBars(_ genres: [GenreSummary]) -> some View {
        let most = max(genres.map(\.count).max() ?? 0, 1)
        return VStack(alignment: .leading, spacing: 12) {
            ForEach(Array(genres.prefix(8).enumerated()), id: \.offset) { _, genre in
                HStack(spacing: 20) {
                    Text(verbatim: genre.name).frame(width: 260, alignment: .leading)
                    Capsule().fill(Color.accentColor)
                        .frame(width: max(12, 700 * CGFloat(genre.count) / CGFloat(most)), height: 18)
                    Text(verbatim: String(genre.count)).foregroundStyle(.secondary)
                }
            }
        }
    }

    /// A top-rated title: its page, and its rating under it.
    private func ratedCard(_ title: RatedTitleSummary, outOf: Int) -> some View {
        let rated = title.rating.map { outOf == 10 ? tr("Rated %@ out of 10", $0) : tr("Rated %@ out of 5", $0) }
        return VStack(alignment: .leading, spacing: 10) {
            NavigationLink(value: Route.detail(type: title.type, id: title.id, name: title.name)) {
                PosterLabel(name: title.name, poster: title.poster)
            }
            .posterButton()
            .accessibilityValue(CardSpeech.value(rated))
            if let rated {
                Text(verbatim: rated)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(width: metrics.posterWidth)
    }

    @ViewBuilder
    private func yearReview(_ review: YearReviewSummary) -> some View {
        HStack(spacing: 32) {
            tile(tr("Movies watched"), String(review.movies))
            tile(tr("Episodes watched"), String(review.episodes))
            tile(tr("Hours watched"), String(review.hours))
            if review.busiestMonth >= 0 {
                tile(tr("Busiest month"), monthName(review.busiestMonth))
            }
        }
        if !review.genres.isEmpty {
            genreBars(review.genres)
        }
        if !review.topRated.isEmpty {
            PosterRow(title: tr("Top rated picks"), items: review.topRated) { title in
                ratedCard(title, outOf: 5)
            }
        }
    }

    // MARK: - Loading

    private func load() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            let loaded = try await store.kit.loadStats()
            stats = loaded
            if year == nil { year = loaded.years.first?.intValue }
            await loadReview()
        } catch is CancellationError {
            return
        } catch {
            // Read from the website only for a profile it has; otherwise from the watch history.
            self.error = store.kit.statsFromWebsite
                ? tr("Couldn’t load your stats from the Fetch website.")
                : tr("Couldn’t read your watch history.")
        }
    }

    private func chooseYear(_ choice: Int) {
        guard choice != year else { return }
        year = choice
        review = nil
        Task { await loadReview() }
    }

    private func loadReview() async {
        guard let year else { return }
        reviewError = nil
        do {
            let loaded = try await store.kit.loadYearInReview(year)
            guard year == self.year else { return }
            review = loaded
        } catch is CancellationError {
            return
        } catch {
            guard year == self.year else { return }
            reviewError = tr("Couldn’t load this year’s review.")
        }
    }
}
