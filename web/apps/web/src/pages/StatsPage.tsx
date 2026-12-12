import { userMessage } from "../utils/userMessage";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { DotNumber } from "../components/DotNumber";
import { Link } from "react-router";
import { Award, BarChart3, Film, Flame } from "lucide-react";
import {
  api,
  type DetailedWatchStats,
  type SearchResult,
  type WatchPattern,
  type WatchStats,
  type YearInReviewStats,
} from "../api";
import { useCachedState } from "../hooks/useCachedState";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { allFresh } from "../utils/dataCache";
import { seriesBar, seriesMax } from "../utils/monthlyBars";
import { SECTION_TITLE, KICKER } from "../components/typography";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SelectField } from "../components/SelectField";
import { SectionError } from "../components/SectionError";
import { LoadErrorBanner } from "../components/LoadErrorBanner";
import { PosterGrid } from "../components/PosterGrid";
import { kindWord, metaRun, PosterCard } from "../components/PosterCard";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { formatMinutes } from "./history-groups";
import { mergeGenreCounts } from "../utils/genres";
import { plural } from "../utils/plural";
import { cacheKeys } from "../utils/cacheKeys";

const MONTH_NAMES = [
  "January", "February", "March", "April", "May", "June",
  "July", "August", "September", "October", "November", "December",
];

type Milestone = { label: string; threshold: number; icon: typeof Film };

const MOVIE_MILESTONES: Milestone[] = [
  { label: "10 films", threshold: 10, icon: Film },
  { label: "50 films", threshold: 50, icon: Film },
  { label: "100 films", threshold: 100, icon: Film },
  { label: "250 films", threshold: 250, icon: Film },
  { label: "500 films", threshold: 500, icon: Film },
];

const EPISODE_MILESTONES: Milestone[] = [
  { label: "100 episodes", threshold: 100, icon: BarChart3 },
  { label: "500 episodes", threshold: 500, icon: BarChart3 },
  { label: "1,000 episodes", threshold: 1000, icon: BarChart3 },
  { label: "2,500 episodes", threshold: 2500, icon: BarChart3 },
];

const STREAK_MILESTONES: Milestone[] = [
  { label: "3-day streak", threshold: 3, icon: Flame },
  { label: "7-day streak", threshold: 7, icon: Flame },
  { label: "30-day streak", threshold: 30, icon: Flame },
  { label: "100-day streak", threshold: 100, icon: Flame },
];

function nextMilestone(milestones: Milestone[], value: number) {
  return milestones.find((m) => value < m.threshold) ?? null;
}

const PANEL = "glass-panel rounded-2xl p-5";
const PANEL_STYLE = { border: "1px solid var(--border)", background: "var(--bg-1)" } as const;

/**
 * The rule between figures in the all-time grid: on every cell but the first
 * of its row, at each width — two to a row below `sm`, `smColumns` from `sm` up.
 */
const figureDividers = (index: number, smColumns: number): string => {
  const ruledOnPhone = index % 2 === 1;
  const ruledFromSm = index % smColumns !== 0;
  const phone = ruledOnPhone ? "border-l pl-4" : "";
  const fromSm = ruledFromSm ? "sm:border-l sm:pl-4" : ruledOnPhone ? "sm:border-l-0" : "";
  return `${phone} ${fromSm}`.trim();
};

/** What the title panel needs to open on a poster from this page. */
const toSearchResult = (item: { imdbId: string; type: string; name: string | null; poster: string | null }): SearchResult => ({
  imdbId: item.imdbId,
  type: item.type === "movie" ? "movie" : "series",
  name: item.name ?? item.imdbId,
  year: null,
  poster: item.poster,
  description: null,
  genres: [],
  rating: null,
  inWatchlist: false,
  lists: [],
});

/** A film or a show with an IMDb id, not something logged alongside one. */
const isReviewedTitle = (item: { imdbId: string; type: string; name: string | null }): boolean =>
  item.imdbId.startsWith("tt") &&
  (item.type === "movie" || item.type === "series") &&
  !/\btrailer\b|\bteaser\b/i.test(item.name ?? "");

/**
 * History, narrowed to a genre — where every genre on this page leads.
 *
 * Not the Shelf: its `?genre=` narrows list items, and these counts are of
 * watches, so a genre watched forty times could open on "Nothing on the shelf"
 * (#1102). A year's genre opens at the end of that year, going back; the
 * current year's needs no month, since the list already starts there.
 */
const genreHref = (genre: string, year?: number): string => {
  const params = new URLSearchParams({ genre });
  if (year !== undefined && year < new Date().getFullYear()) params.set("month", `${year}-12`);
  return `/history?${params}`;
};
/** History, opened at a month — where every month on this page leads. */
const monthHref = (month: string): string => `/history?month=${month}`;

/**
 * The stats page: a personal record of what was watched.
 *
 * It leads with the year — in the reader's own artwork, not in tiles — and
 * everything on it goes somewhere: a poster opens the title, a genre opens
 * History filtered to it, a month opens History at that month. It used to be a
 * wall of numbers with no way out: four stat tiles, a chart and two grids of posters
 * that were pictures rather than links.
 */
export function StatsPage() {
  const [stats, setStats, statsMeta] = useCachedState<WatchStats | null>(cacheKeys.statsSummary, null);
  const [detailed, setDetailed, detailedMeta] = useCachedState<DetailedWatchStats | null>(cacheKeys.statsDetailed, null);
  // Whether this mount painted both answers from the cache. Frozen at mount:
  // the skip below may only stand on data that is actually on screen.
  const [openedFromCache] = useState(() => statsMeta.hadCachedValue && detailedMeta.hadCachedValue);
  const [loading, setLoading] = useState(!openedFromCache);
  const [error, setError] = useState<string | null>(null);
  const [refreshError, setRefreshError] = useState<string | null>(null);
  // Read inside `load` without making it a dependency, which would re-run the
  // mount effect each time an answer lands.
  const hasDataRef = useRef(stats !== null && detailed !== null);
  useEffect(() => {
    hasDataRef.current = stats !== null && detailed !== null;
  }, [stats, detailed]);
  const { openTitle } = useTitlePanel();

  // The year you're in, not the one that just ended. A "year in review" that
  // opens on last year reads as stale for the eleven months after January —
  // the current year is listed right above it in the picker, empty-looking by
  // comparison, and nothing says the panel isn't showing it.
  const [year, setYear] = useState(() => new Date().getFullYear());
  // Keyed by the year it answers for, so a slow response for the year just
  // left is never drawn under the year just picked.
  const [yearReview, setYearReview] = useState<YearInReviewStats | null>(null);
  const [yearError, setYearError] = useState<{ year: number; message: string } | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const [s, d] = await Promise.all([
        api.getWatchStats(signal),
        api.getDetailedStats(signal),
      ]);
      if (signal?.aborted) return;
      setStats(s);
      setDetailed(d);
      // Set here as well as by the effect above: the effect runs after the
      // commit, and a refresh that fails in between — the figures already
      // painted — would otherwise read "nothing on screen" and swap them for
      // the full-page error.
      hasDataRef.current = true;
      setError(null);
      setRefreshError(null);
    } catch (err) {
      if (signal?.aborted) return;
      const message = userMessage(err, "Failed to load stats");
      // A refresh that fails over figures already on screen (from the cache, or
      // an earlier load) says so above them rather than replacing the page:
      // the last answer is still good (#1133).
      if (hasDataRef.current) setRefreshError(message);
      else setError(message);
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
    // Both come from useCachedState, which memoises its setter on the cache key
    // — constant here — so this is a truthful dependency list rather than a new
    // callback on every render.
  }, [setStats, setDetailed]);

  // Cancelled on unmount so a response can't land under whoever is signed in by
  // the time it arrives — leaving a page is as much a reason to drop the answer
  // as switching profile is.
  //
  // Not asked at all when both answers are moments old (#976): a watch or a
  // rating anywhere drops them, so fresh here means current. Only when the mount
  // opened on them, though: a warm-up landing between the first render and this
  // effect makes the keys fresh while the page is still on its skeleton with
  // nothing to show, and skipping then left it there for good.
  useEffect(() => {
    if (openedFromCache && allFresh([cacheKeys.statsSummary, cacheKeys.statsDetailed])) return;
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load, openedFromCache]);

  // The panel can log a watch or change a rating, and every figure here is
  // built from those. Closing it asks for all three again.
  const [yearReload, setYearReload] = useState(0);
  useOnTitleClose(({ wrote }) => {
    if (!wrote) return;
    void load();
    setYearReload((n) => n + 1);
  });

  useEffect(() => {
    let cancelled = false;
    api.getYearInReview(year)
      .then((data) => { if (!cancelled) { setYearReview(data); setYearError(null); } })
      .catch((err) => {
        if (!cancelled) setYearError({ year, message: userMessage(err, `Couldn't load your ${year} summary.`) });
      });
    return () => { cancelled = true; };
  }, [year, yearReload]);

  // Every year with history, not just the last six: imported history from
  // years back was otherwise unreachable here (#1134). The last six stay listed
  // whatever the answer, so the picker works before it lands or if it fails.
  const [historyYears, setHistoryYears] = useState<number[]>([]);
  const [historyYearsFailed, setHistoryYearsFailed] = useState(false);
  useEffect(() => {
    let cancelled = false;
    Promise.resolve()
      .then(() => api.getWatchHistoryMonths())
      .then((months) => {
        if (cancelled) return;
        setHistoryYearsFailed(false);
        setHistoryYears(months.map((m) => Number(m.month.slice(0, 4))).filter((y) => Number.isInteger(y) && y > 1900));
      })
      // The recent years stay listed either way; this only says older ones may be missing, and
      // keeps whatever an earlier answer listed.
      .catch(() => {
        if (!cancelled) setHistoryYearsFailed(true);
      });
    return () => { cancelled = true; };
  }, [yearReload]);
  // When you watch (#1318): asked on its own, so a failure here only leaves
  // the section out rather than taking the page's figures with it.
  const [pattern, setPattern] = useState<WatchPattern | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    Promise.resolve()
      .then(() => api.getWatchPattern(controller.signal))
      .then((answer) => {
        if (!controller.signal.aborted) setPattern(answer);
      })
      .catch(() => {
        // Nothing to say: the section is extra, and the rest of the page stands.
      });
    return () => controller.abort();
  }, [yearReload]);

  const yearOptions = useMemo(() => {
    const thisYear = new Date().getFullYear();
    const recent = Array.from({ length: 6 }, (_, i) => thisYear - i);
    return [...new Set([...recent, ...historyYears, year])].sort((a, b) => b - a);
  }, [historyYears, year]);

  const review = yearReview?.year === year ? yearReview : null;
  const reviewError = yearError?.year === year ? yearError.message : null;

  // "Stats", as the navigation calls it.
  const header = <PageHeader title="Stats" className="" />;

  // Over figures already on screen, populated or empty: a refresh that failed says so with Retry,
  // which also asks for the year list again.
  const refreshBanner = refreshError ? (
    <LoadErrorBanner
      className=""
      message={`Couldn't refresh your stats: ${refreshError}`}
      onRetry={() => {
        setRefreshError(null);
        setYearReload((n) => n + 1);
        void load();
      }}
    />
  ) : null;

  if (error) {
    return (
      <PageFrame className="space-y-6">
        {header}
        <SectionError
          variant="page"
          message={error}
          onRetry={() => {
            setError(null);
            setLoading(true);
            void load();
          }}
        />
      </PageFrame>
    );
  }

  if (loading) {
    return (
      <PageFrame className="space-y-6">
        {header}
        <div className="skeleton h-10 w-2/3 rounded-xl" />
        <div className="grid grid-cols-3 gap-3 sm:grid-cols-5">
          {Array.from({ length: 5 }).map((_, i) => (
            <div key={i} className={`skeleton aspect-poster rounded-2xl ${i > 2 ? "hidden sm:block" : ""}`} />
          ))}
        </div>
        <div className="skeleton h-64 rounded-2xl" />
      </PageFrame>
    );
  }

  /*
   * A profile with no watch history has nothing to compute statistics from, and
   * the page rendered that as four zero tiles, a flat chart, an empty genre list
   * and "No badges earned yet — keep watching!" — a screen that reads as a
   * failure and offers no way out of it. Every other page says what its empty
   * state means and points somewhere; this was the one that said nothing.
   *
   * `stats` is non-null by here (the error and loading branches have both
   * returned), and the two counts are of watch-event rows, so no rows means
   * both are zero — the same condition as `totalPlays === 0`, stated in the
   * terms the figures below use.
   */
  if (stats && stats.totalMovies === 0 && stats.totalEpisodes === 0) {
    return (
      <PageFrame className="space-y-6">
        {header}
        {refreshBanner}
        <EmptyState
          title="Nothing watched yet"
          action={<Link to="/search" className={EMPTY_STATE_ACTION}>Find something to watch &rarr;</Link>}
        >
          {/* The expected state for a new profile, not a fault — and the reason
              the streaks and badges are missing rather than broken. */}
          Every figure here — streaks, genres, badges, your year in review — is built from your watch history.
        </EmptyState>
      </PageFrame>
    );
  }

  // The month in progress, said as what it is. Comparing it with the whole of
  // last month put a red "−12 vs last month" on the first of every month, for
  // a month that had barely begun; a comparison waits until both are over.
  const thisMonth = (() => {
    const current = detailed?.monthly.at(-1);
    if (!current) return null;
    const now = new Date();
    const key = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
    if (current.month !== key) return null;
    return current.movies + current.episodes;
  })();

  // One taxonomy: a show's "Sci-Fi & Fantasy" counts towards "Science
  // Fiction" and "Fantasy", as a film's would.
  const genres = mergeGenreCounts(detailed?.genreDistribution ?? []);
  const yearGenres = mergeGenreCounts(review?.topGenres ?? []);
  // A real title, reviewed: a film or show with an IMDb id. A trailer logged
  // as a watch is neither, and topped the list on its parent film's score.
  const bestReviewed = (detailed?.topRated ?? []).filter(isReviewedTitle);
  const yearTopRated = (review?.topRated ?? []).filter(isReviewedTitle);

  const maxGenreCount = genres[0]?.count ?? 1;
  const networks = detailed?.topNetworks ?? [];
  const networkCoverage = detailed?.networkCoverage;
  const maxNetworkEpisodes = Math.max(1, ...networks.map((n) => n.episodes));
  const mostWatched = review?.mostWatched ?? [];
  const yearIsEmpty = review !== null && review.totalMovies === 0 && review.totalEpisodes === 0;
  const busiestMonth =
    review && review.busiestMonth !== null
      ? { name: MONTH_NAMES[review.busiestMonth], key: `${year}-${String(review.busiestMonth + 1).padStart(2, "0")}` }
      : null;

  // The all-time figures, in reading order. "Plays" counts every play,
  // rewatches included; "Last 7 days" leaves out watches with no known date.
  const allTimeFigures: { label: string; value: number; unit: readonly [string, string] | null }[] = stats
    ? [
        { label: "Films", value: stats.totalMovies, unit: null },
        { label: "Episodes", value: stats.totalEpisodes, unit: null },
        { label: "Plays", value: stats.totalPlays, unit: null },
        { label: "Last 7 days", value: stats.playsThisWeek, unit: ["play", "plays"] },
        // Rounded to whole hours: a minute-precise figure would claim
        // a precision the run times — a show's usual episode length —
        // never had.
        ...(stats.totalRuntimeMinutes !== undefined
          ? [{ label: "Hours watched", value: Math.round(stats.totalRuntimeMinutes / 60), unit: ["hour", "hours"] as const }]
          : []),
        { label: "Current streak", value: detailed?.currentStreak ?? 0, unit: ["day", "days"] },
        { label: "Longest streak", value: detailed?.longestStreak ?? 0, unit: ["day", "days"] },
      ]
    : [];
  const smColumns = allTimeFigures.length > 6 ? 4 : 3;

  return (
    <PageFrame className="space-y-10">
      {/* ── The year, first ─────────────────────────────────────────────
          The page is a record of a year of watching, so it opens on the year
          and on the picker that changes it. That picker used to sit beside the
          last block on the page, below everything it didn't affect. */}
      {refreshBanner}
      <section aria-labelledby="stats-year" className="space-y-6">
        <PageHeader
          title="Stats"
          className=""
          actions={
          <SelectField
            aria-label="Year in review: year"
            value={year}
            onChange={(e) => setYear(Number(e.target.value))}
            className="rounded-lg py-1.5 pl-3 pr-8 text-sm"
          >
            {yearOptions.map((y) => (
              <option key={y} value={y}>{y}</option>
            ))}
          </SelectField>
          }
        />

        {historyYearsFailed && (
          <p role="status" className="flex flex-wrap items-center gap-2 text-xs" style={{ color: "var(--text-mute)" }}>
            Couldn&apos;t check for older years with history, so some may be missing.
            <button
              type="button"
              className="font-medium text-accent-text underline-offset-2 hover:underline"
              onClick={() => setYearReload((n) => n + 1)}
            >
              Retry
            </button>
          </p>
        )}

        <div>
          <h2 id="stats-year" className={KICKER} style={{ color: "var(--text-mute)" }}>{year} in review</h2>
          {reviewError ? (
            <div className="mt-2">
              <SectionError message={reviewError} onRetry={() => setYearReload((n) => n + 1)} />
            </div>
          ) : !review ? (
            <div className="skeleton mt-3 h-10 w-2/3 rounded-xl" />
          ) : yearIsEmpty ? (
            <p className="mt-2 text-xl font-semibold" style={{ color: "var(--text-dim)" }}>
              Nothing logged in {year}.
            </p>
          ) : (
            <>
              {/* Said as a sentence, in the page's largest type, rather than
                  boxed into four tiles: these are one fact about one year. */}
              <p className="mt-2 text-balance text-title1 font-bold leading-tight tracking-[-0.02em] sm:text-large-title" style={{ color: "var(--text)" }}>
                {[
                  review.totalMovies > 0 ? plural(review.totalMovies, "film", "films") : null,
                  review.totalEpisodes > 0 ? plural(review.totalEpisodes, "episode", "episodes") : null,
                ].filter(Boolean).join(" and ")}
                .
              </p>
              <p className="mt-1.5 text-callout" style={{ color: "var(--text-dim)" }}>
                {review.totalRuntimeMinutes > 0 && <>About {formatMinutes(review.totalRuntimeMinutes)} of watching. </>}
                {busiestMonth?.name && (
                  <>
                    Busiest in{" "}
                    <Link to={monthHref(busiestMonth.key)} className="tap-target font-medium text-accent-text underline-offset-2 hover:underline">
                      {busiestMonth.name}
                    </Link>
                    , with {review.busiestMonthCount.toLocaleString()} watched.
                  </>
                )}
              </p>
            </>
          )}
        </div>

        {/* The year in its own artwork: what was actually watched, most first. */}
        {mostWatched.length > 0 && (
          <div>
            <h3 className={`mb-3 ${KICKER}`} style={{ color: "var(--text-dim)" }}>Most watched</h3>
            <PosterGrid density="compact">
              {mostWatched.slice(0, 10).map((item, index) => (
                <PosterCard
                  key={`${item.type}:${item.imdbId}`}
                  poster={item.poster}
                  name={item.name}
                  eager={index < 5}
                  onOpen={() => openTitle(toSearchResult(item))}
                  meta={metaRun(
                    kindWord(item.type),
                    item.type === "series"
                      ? plural(item.plays, "episode", "episodes")
                      : item.plays > 1 ? `${item.plays} plays` : null
                  )}
                />
              ))}
            </PosterGrid>
          </div>
        )}

        {yearTopRated.length > 0 && (
          <div>
            <h3 className={`mb-3 ${KICKER}`} style={{ color: "var(--text-dim)" }}>Your top rated</h3>
            <PosterGrid density="compact">
              {yearTopRated.map((item) => (
                <PosterCard
                  key={`${item.type}:${item.imdbId}`}
                  poster={item.poster}
                  name={item.name ?? item.imdbId}
                  onOpen={() => openTitle(toSearchResult(item))}
                  meta={kindWord(item.type)}
                  // Your own rating wears stars, here and on History. A
                  // community score is a number — see the grid further down.
                  rating={{ source: "mine", value: item.rating }}
                />
              ))}
            </PosterGrid>
          </div>
        )}

        {yearGenres.length > 0 && (
          <div>
            <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-dim)" }}>Genres this year</h3>
            <ul className="flex flex-wrap gap-2">
              {yearGenres.map((g) => (
                <li key={g.genre}>
                  <Link
                    to={genreHref(g.genre, year)}
                    aria-label={`${g.genre}, ${g.count} watched this year. Show ${g.genre} in your history`}
                    className="inline-block rounded-full px-3 py-1.5 text-xs transition-colors hover:bg-[var(--surface)] [@media(pointer:coarse)]:py-3.5 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
                    style={{ border: "1px solid var(--border)", background: "var(--surface-strong)", color: "var(--text)" }}
                  >
                    {g.genre} <span style={{ color: "var(--text-mute)" }}>{g.count}</span>
                  </Link>
                </li>
              ))}
            </ul>
          </div>
        )}
      </section>

      {/* ── Monthly activity ── */}
      {detailed && detailed.monthly.length > 0 && (
        <section className={PANEL} style={PANEL_STYLE} aria-labelledby="stats-monthly">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
            <h2 id="stats-monthly" className={SECTION_TITLE} style={{ color: "var(--text)" }}>Last 12 months</h2>
            {thisMonth !== null && (
              <span className="text-xs font-medium" style={{ color: "var(--text-dim)" }}>
                {plural(thisMonth, "watch", "watches")} so far this month
              </span>
            )}
          </div>
          <MonthlyChart monthly={detailed.monthly} />
        </section>
      )}

      {/* ── When you watch ── */}
      {pattern && hasPlays(pattern) && (
        <section className={PANEL} style={PANEL_STYLE} aria-labelledby="stats-pattern">
          <h2 id="stats-pattern" className={`mb-4 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>When you watch</h2>
          <WatchPatternChart pattern={pattern} />
        </section>
      )}

      {/* ── Genres, all time ── */}
      {genres.length > 0 && (
        <section className={PANEL} style={PANEL_STYLE} aria-labelledby="stats-genres">
          <h2 id="stats-genres" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>Genres, all time</h2>
          <ul>
            {genres.map((g) => (
              <li key={g.genre}>
                {/* The whole row is the link: the name, the bar and the count
                    are one thing to click, and it opens the library on it. */}
                <Link
                  to={genreHref(g.genre)}
                  aria-label={`${g.genre}, ${g.count} watched. Show ${g.genre} in your history`}
                  className="group -mx-2 flex items-center gap-3 rounded-lg px-2 py-1.5 [@media(pointer:coarse)]:min-h-11 transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                >
                  <span className="w-28 shrink-0 truncate text-sm group-hover:text-accent-text" style={{ color: "var(--text)" }}>{g.genre}</span>
                  <span className="h-2 flex-1 overflow-hidden rounded-full" style={{ background: "var(--surface-strong)" }}>
                    <span
                      className="block h-full rounded-full bg-chart-film transition-[width] duration-slow"
                      style={{ width: `${(g.count / maxGenreCount) * 100}%` }}
                    />
                  </span>
                  <span className="meta w-8 text-right" style={{ color: "var(--text-mute)" }}>{g.count}</span>
                </Link>
              </li>
            ))}
          </ul>
        </section>
      )}

      {/* ── Top networks ── */}
      {networks.length > 0 && (
        <section className={PANEL} style={PANEL_STYLE} aria-labelledby="stats-networks">
          <h2 id="stats-networks" className={`mb-3 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>Top networks</h2>
          <ul>
            {networks.map((n) => (
              <li key={n.network} className="flex items-center gap-3 py-1.5">
                <span className="w-28 shrink-0 truncate text-sm" style={{ color: "var(--text)" }}>{n.network}</span>
                {/* The bar repeats the episode count beside it, for the eye. */}
                <span aria-hidden="true" className="h-2 flex-1 overflow-hidden rounded-full" style={{ background: "var(--surface-strong)" }}>
                  <span
                    className="block h-full rounded-full bg-chart-episode transition-[width] duration-slow"
                    style={{ width: `${(n.episodes / maxNetworkEpisodes) * 100}%` }}
                  />
                </span>
                <span className="meta shrink-0 text-right" style={{ color: "var(--text-mute)" }}>
                  {plural(n.episodes, "episode", "episodes")} · {plural(n.shows, "show", "shows")}
                </span>
              </li>
            ))}
          </ul>
          {/* A network is only known once a show's details have been
              fetched, so the list can stand on part of what was watched. */}
          {networkCoverage && networkCoverage.known < networkCoverage.total && (
            <p className="mt-3 text-xs" style={{ color: "var(--text-mute)" }}>
              Based on {networkCoverage.known.toLocaleString()} of {plural(networkCoverage.total, "show", "shows")}. The others have
              no known network yet.
            </p>
          )}
        </section>
      )}

      {/* ── Highest rated among what was watched ── */}
      {bestReviewed.length > 0 && (
        <section aria-labelledby="stats-top-rated">
          <h2 id="stats-top-rated" className={`mb-1 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
            Best reviewed
          </h2>
          <p className="mb-3 text-sm" style={{ color: "var(--text-dim)" }}>
            Of everything you have watched, by TMDB score.
          </p>
          <PosterGrid density="compact">
            {bestReviewed.map((item) => (
              <PosterCard
                key={`${item.type}:${item.imdbId}`}
                poster={item.poster}
                name={item.name}
                onOpen={() => openTitle(toSearchResult(item))}
                meta={kindWord(item.type)}
                // A community score: a number, with whose it is beside it.
                rating={item.rating != null ? { source: "tmdb", value: item.rating } : null}
              />
            ))}
          </PosterGrid>
        </section>
      )}

      {/* ── All time ── */}
      {stats && (
        <section aria-labelledby="stats-all-time" className="space-y-4">
          <h2 id="stats-all-time" className={SECTION_TITLE} style={{ color: "var(--text)" }}>All time</h2>
          {/* Ruled rows of figures rather than bordered tiles. The hours
              figure is only there when the API reports one (#1316): with it
              the seven figures sit four and three from `sm` up, without it
              the six sit three and three (#1320). */}
          <dl
            className={`${PANEL} grid grid-cols-2 gap-y-4 ${smColumns === 4 ? "sm:grid-cols-4" : "sm:grid-cols-3"}`}
            style={PANEL_STYLE}
          >
            {allTimeFigures.map((figure, i) => (
              <div
                key={figure.label}
                className={`flex flex-col-reverse gap-1 px-1 sm:px-4 ${figureDividers(i, smColumns)}`}
                style={{ borderColor: "var(--border)" }}
              >
                <dt className="meta-row" style={{ color: "var(--text-mute)" }}>{figure.label}</dt>
                {/* The number in the wordmark's dots, the unit in type: the
                    figure is what the screen is for, and "days" is a word. */}
                <dd className="flex min-w-0 items-end gap-2 leading-none" style={{ color: "var(--text)" }}>
                  <DotNumber value={figure.value.toLocaleString()} className="text-title1" />
                  {figure.unit && (
                    <span className="text-callout font-semibold" style={{ color: "var(--text-dim)" }}>
                      {figure.value === 1 ? figure.unit[0] : figure.unit[1]}
                    </span>
                  )}
                </dd>
              </div>
            ))}
          </dl>
          <MilestoneBadges
            totalMovies={stats.totalMovies}
            totalEpisodes={stats.totalEpisodes}
            longestStreak={detailed?.longestStreak ?? 0}
          />
        </section>
      )}
    </PageFrame>
  );
}

// Below `sm` the chart pages in half-years (#1206): twelve columns share
// ~380px there, and each month's link has to clear a 44px tap target.
const COMPACT_QUERY = "(max-width: 639px)";
// Months a phone shows at once — six keeps every column's link past 44px
// wide at 390px. `sm` and up render all twelve, as before.
const COMPACT_MONTHS = 6;

/**
 * The pager's months said as words: "Jul – Dec 2026" for the range on
 * screen, `Show Jan–Jun 2026` for where a button would take you — the
 * `dash` tells them apart. Years only where they change across the span.
 */
function monthSpanLabel(first: string, last: string, dash: string): string {
  const firstDate = new Date(`${first}-15`);
  const lastDate = new Date(`${last}-15`);
  const short = (date: Date) => date.toLocaleDateString(undefined, { month: "short" });
  if (first === last) return `${short(firstDate)} ${firstDate.getFullYear()}`;
  if (firstDate.getFullYear() === lastDate.getFullYear()) {
    return `${short(firstDate)}${dash}${short(lastDate)} ${lastDate.getFullYear()}`;
  }
  return `${short(firstDate)} ${firstDate.getFullYear()}${dash}${short(lastDate)} ${lastDate.getFullYear()}`;
}

/**
 * The last twelve months, as two series on two scales.
 *
 * Episodes above, films below, each band scaled to its own tallest month — see
 * `utils/monthlyBars` for why they stopped sharing an axis. Every month is a
 * link to History at that month, and its accessible name carries both counts,
 * so the chart is its own text alternative: twelve links, each saying what its
 * column shows.
 *
 * Below `sm` the chart pages through the year in half-years instead of
 * scrolling: twelve tap targets cannot share a phone's width (#1206). On
 * the wider widths the overflow still scrolls inside the chart rather
 * than being clipped at the page edge — a chart is one of the things
 * SC 1.4.10 allows to scroll sideways.
 */
function MonthlyChart({ monthly }: { monthly: DetailedWatchStats["monthly"] }) {
  // Over every month whichever page is on, so a bar keeps its height when
  // the phone pager moves it in and out of view (#1206, step 3).
  const episodeMax = seriesMax(monthly.map((m) => m.episodes));
  const filmMax = seriesMax(monthly.map((m) => m.movies));

  const compact = useMediaQuery(COMPACT_QUERY);
  // `page` counts windows back from the latest, so 0 is always the newest
  // six months. Counting in whole windows is what keeps the pager from
  // ever landing mid-window.
  const [page, setPage] = useState(0);
  const start = Math.max(0, monthly.length - COMPACT_MONTHS - page * COMPACT_MONTHS);
  const shown = compact ? monthly.slice(start, start + COMPACT_MONTHS) : monthly;
  // The window each direction would land on; empty at that end, which is
  // the disable condition — and, when set, the button's name.
  const earlier = monthly.slice(Math.max(0, start - COMPACT_MONTHS), start);
  const later = monthly.slice(start + COMPACT_MONTHS, start + 2 * COMPACT_MONTHS);
  const earlierLabel =
    earlier.length > 0 ? `Show ${monthSpanLabel(earlier[0]!.month, earlier.at(-1)!.month, "–")}` : undefined;
  const laterLabel =
    later.length > 0 ? `Show ${monthSpanLabel(later[0]!.month, later.at(-1)!.month, "–")}` : undefined;

  const band = (value: number, max: number, color: string, heightClass: string) => {
    const bar = seriesBar(value, max);
    return (
      <span className={`relative flex w-full flex-col justify-end ${heightClass}`}>
        {/* Rides its own bar: `bottom` is the bar's height, so the number
            sits on it whatever that height turns out to be. */}
        {bar.value > 0 && (
          <span
            className="meta pointer-events-none absolute inset-x-0 text-center"
            style={{ bottom: `calc(${bar.height}% + 2px)`, color: "var(--text-mute)" }}
          >
            {bar.value}
          </span>
        )}
        {bar.value > 0 ? (
          <span className={`block w-full rounded-t transition-[height,opacity] duration-slow ${color}`} style={{ height: `${bar.height}%` }} />
        ) : (
          <span
            className="block w-full rounded border border-dashed"
            style={{ height: `${bar.height}%`, minHeight: "3px", background: "var(--surface-strong)", borderColor: "var(--border-strong)" }}
          />
        )}
      </span>
    );
  };

  // Each band says what it counts and how tall its tallest bar is, so the two
  // scales are read as two small charts rather than as one where a 6-film bar
  // seems to outweigh a 12-episode one.
  const scaleLabel = (what: string, max: number) => (
    <span className="block text-2xs leading-tight" style={{ color: "var(--text-mute)" }}>
      <span className="font-semibold" style={{ color: "var(--text-dim)" }}>{what}</span>
      <br />
      top <span className="num">{max}</span>
    </span>
  );

  return (
    <div>
      {compact && (
        <div className="mb-3 flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
          {/* The window said out loud, and the way either side of it. The
              buttons clear a 44px touch target: on a phone they are the
              chart's main controls, so they are not tap-toy-sized. */}
          <p className="text-xs font-medium" style={{ color: "var(--text-dim)" }} aria-live="polite">
            {monthSpanLabel(shown[0]!.month, shown.at(-1)!.month, " – ")}
          </p>
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => setPage(page + 1)}
              disabled={earlier.length === 0}
              aria-label={earlierLabel}
              className="btn-secondary btn-sm min-h-11"
            >
              Earlier
            </button>
            <button
              type="button"
              onClick={() => setPage(page - 1)}
              disabled={later.length === 0}
              aria-label={laterLabel}
              className="btn-secondary btn-sm min-h-11"
            >
              Later
            </button>
          </div>
        </div>
      )}
      <div className="flex">
        {/* The bands' own labels, level with each band (pt-4, then 104px;
            then the 32px between bands, then 56px), outside the chart so
            they stay put while the months scroll or page. Read by sight;
            each month's link already says both counts in words. */}
        <div aria-hidden="true" className="w-14 flex-none pr-1 pt-4">
          <div className="h-[104px]">{scaleLabel("Episodes", episodeMax)}</div>
          <div className="mt-8 h-[56px]">{scaleLabel("Films", filmMax)}</div>
        </div>
      <div className={compact ? "-mx-1 min-w-0 flex-1 px-1 pb-1" : "-mx-1 min-w-0 flex-1 overflow-x-auto px-1 pb-1"}>
        <ol className={compact ? "flex gap-0.5" : "flex min-w-[18rem] gap-0.5 sm:gap-1.5"} aria-label="Films and episodes watched in each of the last 12 months">
          {shown.map((m) => {
            const date = new Date(m.month + "-15");
            const full = date.toLocaleDateString(undefined, { month: "long", year: "numeric" });
            return (
              <li key={m.month} className="min-w-0 flex-1">
                <Link
                  to={monthHref(m.month)}
                  aria-label={`${full}: ${plural(m.episodes, "episode", "episodes")}, ${plural(m.movies, "film", "films")}. Open in History`}
                  title={`${full} — open in History`}
                  className="group flex flex-col items-center gap-1 rounded-lg px-0.5 pb-1 pt-4 transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
                >
                  {band(m.episodes, episodeMax, "bg-chart-episode", "h-[104px]")}
                  {/* The films' band, under a hairline: a second axis, not a
                      continuation of the first. */}
                  <span className="mt-4 block w-full border-t pt-4" style={{ borderColor: "var(--border)" }}>
                    {band(m.movies, filmMax, "bg-chart-film", "h-[56px]")}
                  </span>
                  <span className="meta-row" style={{ color: "var(--text-mute)" }}>
                    {date.toLocaleDateString(undefined, { month: "short" })}
                  </span>
                </Link>
              </li>
            );
          })}
        </ol>
      </div>
      </div>
      <div className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-1 text-xs" style={{ color: "var(--text-dim)" }}>
        <span className="flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-chart-episode" /> Episodes
        </span>
        <span className="flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-chart-film" /> Films
        </span>
        <span style={{ color: "var(--text-mute)" }}>Each band has its own scale. Pick a month to see it in History.</span>
      </div>
    </div>
  );
}

/** Whether there is anything for "When you watch" to draw. */
const hasPlays = (pattern: WatchPattern): boolean =>
  pattern.weekdays.some((n) => n > 0) || pattern.hours.some((n) => n > 0);

// A week that starts on a Monday (1 January 2024), read in UTC, so the names
// come out in the reader's language without their zone moving the day.
const weekdayName = (isoIndex: number, style: "short" | "long"): string =>
  new Intl.DateTimeFormat(undefined, { weekday: style, timeZone: "UTC" }).format(new Date(Date.UTC(2024, 0, 1 + isoIndex)));
const hourName = (hour: number): string =>
  new Intl.DateTimeFormat(undefined, { hour: "numeric", timeZone: "UTC" }).format(new Date(Date.UTC(2024, 0, 1, hour)));

/**
 * One row of bars, each scaled to the row's tallest. Every bar carries its own
 * name and count, so the row reads as a list of figures without the picture.
 */
function PatternBars({
  counts,
  label,
  name,
  heightClass,
  gapClass,
}: {
  counts: number[];
  label: string;
  name: (index: number) => string;
  heightClass: string;
  gapClass: string;
}) {
  const max = Math.max(1, ...counts);
  return (
    <ul className={`flex items-end ${gapClass} ${heightClass}`} aria-label={label}>
      {counts.map((count, i) => (
        <li key={i} className="flex h-full min-w-0 flex-1 flex-col justify-end">
          <span
            role="img"
            aria-label={`${name(i)}: ${plural(count, "play", "plays")}`}
            title={`${name(i)}: ${plural(count, "play", "plays")}`}
            className={`block w-full rounded-t ${count > 0 ? "bg-chart-film" : ""}`}
            style={
              count > 0
                ? { height: `${(count / max) * 100}%` }
                : { height: "3px", background: "var(--surface-strong)" }
            }
          />
        </li>
      ))}
    </ul>
  );
}

/**
 * Plays by weekday and by hour of day, in the reader's own time zone (#1318):
 * two small rows of bars, the week's seven and the day's twenty-four.
 */
function WatchPatternChart({ pattern }: { pattern: WatchPattern }) {
  const ticks = new Set([0, 6, 12, 18]);
  return (
    <div className="space-y-6">
      <div>
        <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-dim)" }}>By day of the week</h3>
        <PatternBars
          counts={pattern.weekdays}
          label="Plays by day of the week"
          name={(i) => weekdayName(i, "long")}
          heightClass="h-20"
          gapClass="gap-2"
        />
        <div aria-hidden="true" className="mt-1 flex gap-2">
          {pattern.weekdays.map((_, i) => (
            <span key={i} className="meta-row min-w-0 flex-1 truncate text-center" style={{ color: "var(--text-mute)" }}>
              {weekdayName(i, "short")}
            </span>
          ))}
        </div>
      </div>
      <div>
        <h3 className={`mb-2 ${KICKER}`} style={{ color: "var(--text-dim)" }}>By hour of the day</h3>
        <PatternBars
          counts={pattern.hours}
          label="Plays by hour of the day"
          name={hourName}
          heightClass="h-16"
          gapClass="gap-px sm:gap-0.5"
        />
        <div aria-hidden="true" className="mt-1 flex gap-px sm:gap-0.5">
          {pattern.hours.map((_, i) => (
            <span key={i} className="meta-row min-w-0 flex-1 overflow-visible whitespace-nowrap" style={{ color: "var(--text-mute)" }}>
              {ticks.has(i) ? hourName(i) : ""}
            </span>
          ))}
        </div>
      </div>
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
        Days and hours in {pattern.timeZone === "UTC" ? "UTC" : `${pattern.timeZone.replace(/_/g, " ")} time`}. Watches with no
        known date are left out.
      </p>
    </div>
  );
}

function MilestoneBadges({
  totalMovies,
  totalEpisodes,
  longestStreak,
}: {
  totalMovies: number;
  totalEpisodes: number;
  longestStreak: number;
}) {
  const groups = [
    { value: totalMovies, milestones: MOVIE_MILESTONES },
    { value: totalEpisodes, milestones: EPISODE_MILESTONES },
    { value: longestStreak, milestones: STREAK_MILESTONES },
  ];

  // The highest reached in each kind, not every step on the way: "100 films"
  // says "10" and "50" already, and eleven chips read as a badge dump.
  const earned = groups.flatMap(({ value, milestones }) => {
    const reached = milestones.filter((m) => value >= m.threshold);
    return reached.length > 0 ? [reached[reached.length - 1]!] : [];
  });
  const upcoming = groups
    .map(({ value, milestones }) => {
      const next = nextMilestone(milestones, value);
      return next ? { ...next, value } : null;
    })
    .filter((m): m is Milestone & { value: number } => m !== null);

  if (earned.length === 0 && upcoming.length === 0) return null;

  return (
    <section className="glass-panel rounded-2xl p-5" style={{ border: "1px solid var(--border)", background: "var(--bg-1)" }}>
      <h2 className={`mb-4 flex items-center gap-2 ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>
        <Award className="h-5 w-5" style={{ color: "var(--text-dim)" }} /> Milestones
      </h2>
      {earned.length > 0 ? (
        <div className="flex flex-wrap gap-2">
          {earned.map((m) => (
            <span
              key={m.label}
              // Earned reads brighter than what is still to come, in the
              // page's own neutrals: the warning colour said something was
              // wrong with a thing that went right.
              className="flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs font-semibold"
              style={{ border: "1px solid var(--border-strong)", background: "var(--surface-strong)", color: "var(--text)" }}
            >
              <m.icon className="h-3.5 w-3.5" /> {m.label}
            </span>
          ))}
        </div>
      ) : (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>None reached yet. The next ones are below.</p>
      )}
      {upcoming.length > 0 && (
        <div className="mt-3 flex flex-wrap gap-2">
          {upcoming.map((m) => (
            <span
              key={m.label}
              className="flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs font-medium"
              style={{ border: "1px dashed var(--border-strong)", color: "var(--text-dim)" }}
            >
              <m.icon className="h-3.5 w-3.5" /> {m.label}{" "}
              <span style={{ color: "var(--text-mute)" }}>
                {m.value.toLocaleString()} of {m.threshold.toLocaleString()}
              </span>
            </span>
          ))}
        </div>
      )}
    </section>
  );
}
