import { userMessage } from "../utils/userMessage";
import { DotNumber } from "../components/DotNumber";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { CalendarPlus, Check, ChevronLeft, ChevronRight, X } from "lucide-react";
import { api, markWatchStateStale, runtimeConfig, type CalendarEntry, type SearchResult } from "../api";
import { useOnTitleClose, useTitlePanel } from "../components/media-detail/titlePanel";
import { Poster } from "../components/Poster";
import { LandscapeCard } from "../components/LandscapeCard";
import { EmptyState, EMPTY_STATE_ACTION } from "../components/EmptyState";
import { LoadErrorBanner } from "../components/LoadErrorBanner";
import { SectionError } from "../components/SectionError";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SegmentedControl, type SegmentedOption } from "../components/SegmentedControl";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useExitAnimation } from "../hooks/useExitAnimation";
import { useVisualViewport } from "../hooks/useVisualViewport";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useMediaQuery } from "../hooks/useMediaQuery";
import { useScrollLock } from "../hooks/useScrollLock";
import { useHistoryParam } from "../hooks/useHistoryParam";
import { useCachedState } from "../hooks/useCachedState";
import { useClockBoundary } from "../hooks/useClockBoundary";
import { useToast } from "../hooks/useToast";
import { calendarAgendaCacheKey } from "../utils/routePrefetch";
import { agendaWindow } from "../utils/calendarDate";
import { firstDayOfWeek, useWeekStartOverride } from "../utils/weekStart";
import { SECTION_TITLE, KICKER, MICRO_LABEL } from "../components/typography";
import {
  calendarEntryBadge,
  calendarEntryDay,
  calendarEntryKey as entryKey,
  calendarEntryLabel as entryLabel,
  calendarEntryTime,
} from "../utils/calendarEntry";

/*
 * The calendar.
 *
 * Art-led, like the rest of the app: the agenda is a run of landscape cards —
 * the episode's still where TMDB has one, the title's backdrop where it
 * doesn't — under Today, Tomorrow, This week and Later, and the month grid puts
 * a poster in each day rather than a 12px text chip. It covers what you'd want
 * to know is coming: the next episode of anything you are watching, the
 * premiere of a series on your watchlist, and the release of a film on it.
 *
 * Synopses stay off it. Everything here is unaired, so every synopsis is of an
 * episode you have not seen, and the title panel is one click away for anyone
 * who wants to read ahead.
 *
 * Between the two, the week view (#1315): seven days side by side from the
 * first day of the week the reader's locale or setting names, stacked one
 * above another on a phone.
 *
 * The view, the kind of entry on show, the agenda's range and the month or
 * week on screen are all in the URL, so
 * a reload, a shared link and Back all land where you were.
 *
 * One look back: above the agenda, what aired in the last week and is still
 * unwatched (#1313). The agenda is what is to come, so an episode that aired
 * last night used to fall off the page the morning after, before anyone had
 * caught up with it.
 */

type ViewMode = "agenda" | "week" | "month";
const AGENDA_RANGES = [14, 30, 60, 90] as const;
type AgendaRange = (typeof AGENDA_RANGES)[number];
const DEFAULT_RANGE: AgendaRange = 30;
// How far the month grid, and the week view, page either way: the API
// answers a year each side.
const MONTHS_EACH_WAY = 12;
// Tailwind's `sm`. Below it a day cell is ~50px wide: room for one poster.
const COMPACT_QUERY = "(max-width: 639px)";
// How far back "Aired, not watched" looks, and how many it shows before a
// "Show all" (#1313).
const PAST_DAYS = 7;
const PAST_SHOWN = 10;
// Posters a month cell shows before the rest are counted.
const MONTH_CELL_THUMBS = 3;
const MONTH_CELL_THUMBS_COMPACT = 1;

const VIEW_OPTIONS: SegmentedOption<ViewMode>[] = [
  { value: "agenda", label: "Agenda" },
  { value: "week", label: "Week" },
  { value: "month", label: "Month" },
];

const RANGE_OPTIONS: SegmentedOption<`${AgendaRange}`>[] = AGENDA_RANGES.map((d) => ({
  value: `${d}`,
  label: `${d} days`,
}));

/**
 * What the kind filter leaves on screen: both kinds, films only, or shows
 * only. `movie` and `series` are the URL's words, as they are on Search; a
 * film is a `movie`, and a series' episodes and premieres are `series`.
 */
type EntryFilter = "all" | "movie" | "series";

const TYPE_OPTIONS: SegmentedOption<EntryFilter>[] = [
  { value: "all", label: "All" },
  { value: "movie", label: "Films" },
  { value: "series", label: "Shows" },
];

function matchesFilter(entry: CalendarEntry, filter: EntryFilter): boolean {
  return filter === "all" || (filter === "movie" ? entry.kind === "movie" : entry.kind !== "movie");
}

function toSearchResult(entry: CalendarEntry): SearchResult {
  return {
    imdbId: entry.seriesImdbId,
    type: entry.kind === "movie" ? "movie" : "series",
    name: entry.seriesName,
    year: null,
    poster: entry.poster,
    // The panel's hero, from the first frame rather than once the bundle lands.
    background: entry.backdrop ?? null,
    description: entry.overview,
    genres: [],
    rating: null,
    inWatchlist: false,
    lists: [],
  };
}

function startOfDay(d: Date): Date {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate());
}

function startOfMonth(d: Date): Date {
  return new Date(d.getFullYear(), d.getMonth(), 1);
}

function addMonths(d: Date, n: number): Date {
  return new Date(d.getFullYear(), d.getMonth() + n, 1);
}

/** `n` days on, by the calendar rather than by 24-hour steps, which a DST change would skew. */
function addDays(d: Date, n: number): Date {
  return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n);
}

/** The week-start day (0 = Sunday … 6 = Saturday) on or before `d` (#1127). */
function startOfWeek(d: Date, weekStart: number): Date {
  return addDays(d, -((d.getDay() - weekStart + 7) % 7));
}

function dateKey(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

function sameMonth(a: Date, b: Date): boolean {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth();
}

function monthParam(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;
}

/** The day list's search parameter: `?day=YYYY-MM-DD`. */
const DAY_PARAM = "day";

/** `YYYY-MM-DD` from the URL, or null for anything else. */
function parseDayParam(value: string | null): Date | null {
  const match = value ? /^(\d{4})-(\d{2})-(\d{2})$/.exec(value) : null;
  if (!match) return null;
  const date = new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]));
  return dateKey(date) === value ? date : null;
}

/** `YYYY-MM` from the URL, or null for anything else. */
function parseMonthParam(value: string | null): Date | null {
  const match = value ? /^(\d{4})-(\d{2})$/.exec(value) : null;
  if (!match) return null;
  const month = Number(match[2]);
  if (month < 1 || month > 12) return null;
  return new Date(Number(match[1]), month - 1, 1);
}

function parseRange(value: string | null): AgendaRange {
  const n = Number(value);
  return (AGENDA_RANGES as readonly number[]).includes(n) ? (n as AgendaRange) : DEFAULT_RANGE;
}

function dayDiff(date: Date, today: Date): number {
  return Math.round((startOfDay(date).getTime() - today.getTime()) / 86_400_000);
}

const longDate = (d: Date) => d.toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric" });

const WEEKDAY_LABELS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
// The visible headers are abbreviated to fit seven columns on a phone. The
// column header's accessible name doesn't have that constraint, and "Sun" read
// aloud is a different word.
const WEEKDAY_FULL = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];

/**
 * The weekday headers in display order for a week starting on `weekStart`
 * (0 = Sunday … 6 = Saturday, as `Date#getDay()` counts), each with its full
 * name for the accessible label. The grid's cells are built by `monthWeeks`
 * from the same number, so header order and cell order cannot drift apart
 * (#1127).
 */
function weekdayHeaders(weekStart: number): { label: string; full: string }[] {
  const rotate = <T,>(items: T[]): T[] => [...items.slice(weekStart), ...items.slice(0, weekStart)];
  const labels = rotate(WEEKDAY_LABELS);
  const fulls = rotate(WEEKDAY_FULL);
  return labels.map((label, i) => ({ label, full: fulls[i] ?? label }));
}

/** "4 episodes", or "4 releases" once a film is among them. */
function countLabel(entries: CalendarEntry[]): string {
  const n = entries.length;
  const episodic = entries.every((e) => e.kind !== "movie");
  if (episodic) return `${n} ${n === 1 ? "episode" : "episodes"}`;
  return `${n} ${n === 1 ? "release" : "releases"}`;
}

/** ", 2 watched" for a day where some are, so the count says which part is done. */
function watchedNote(entries: CalendarEntry[]): string {
  const watched = entries.filter((e) => e.watched).length;
  if (watched === 0) return "";
  return watched === entries.length ? ", all watched" : `, ${watched} watched`;
}

/**
 * ", Andor season finale, Severance premiere" for a day with badged entries,
 * so the month grid's day says aloud what its posters' flags show.
 */
function badgeNote(entries: CalendarEntry[]): string {
  const notes = entries.flatMap((e) => {
    const badge = calendarEntryBadge(e);
    return badge ? [`${e.seriesName} ${badge.toLowerCase()}`] : [];
  });
  return notes.length ? `, ${notes.join(", ")}` : "";
}

/** The art an entry leads with: its own still, else the title's backdrop, else the poster. */
function entryArt(entry: CalendarEntry): { art: string | null; isBackdrop: boolean } {
  const wide = entry.still ?? entry.backdrop;
  return wide ? { art: wide, isBackdrop: true } : { art: entry.poster, isBackdrop: false };
}

/**
 * What leads an entry's caption: its time where one is known, whether it has
 * been watched, and what it is. "9:00 PM · S2 E5 · The Name".
 */
function entryCaption(entry: CalendarEntry): string {
  const time = calendarEntryTime(entry);
  return [time, entry.watched ? "Watched" : null, entryLabel(entry)].filter(Boolean).join(" · ");
}

/**
 * What a screen reader hears for an entry: its badge where the caption doesn't
 * already say it (a premiere's does), then the caption.
 */
function entrySpokenLabel(entry: CalendarEntry): string {
  const badge = calendarEntryBadge(entry);
  const caption = entryCaption(entry);
  return badge && !caption.toLowerCase().includes(badge.toLowerCase()) ? `${badge}, ${caption}` : caption;
}

/**
 * Whether an entry can be marked watched right where it sits (#1129): it has
 * aired — its local day is today or past, and where an instant is known, that
 * instant has passed too — and it is not already watched. The tick never
 * offers to mark a future airing, nor something the server already recorded.
 */
function entryCanMarkWatched(entry: CalendarEntry, today: Date, now: Date): boolean {
  if (entry.watched) return false;
  const day = calendarEntryDay(entry);
  if (Number.isNaN(day.getTime()) || day.getTime() > today.getTime()) return false;
  if (entry.airsAt) {
    const at = new Date(entry.airsAt);
    if (!Number.isNaN(at.getTime()) && at.getTime() > now.getTime()) return false;
  }
  // A series needs an episode to name; a film has none. Anything dated but
  // numberless — a bare premiere note — offers no tick.
  return entry.kind === "movie" || (entry.season != null && entry.episode != null);
}

/** The tick's name: "Mark watched: Severance S2 E3"; a film's is its title. */
function markWatchedLabel(entry: CalendarEntry): string {
  const number = entry.season != null && entry.episode != null ? ` S${entry.season} E${entry.episode}` : "";
  return `Mark watched: ${entry.seriesName}${number}`;
}

/**
 * The caption on a card, with the clock drawn in the wordmark's dots: a time
 * is a working number, like a set-top box's. Only the figures and the colon
 * are dots ("9:00"); "PM" and the rest stay type. The whole caption is there
 * as hidden text too, so it reads the same aloud as the plain one.
 */
function EntryCaption({ entry }: { entry: CalendarEntry }) {
  const time = calendarEntryTime(entry);
  const clock = time?.match(/^([\d:.]+)\s*(.*)$/);
  if (!time || !clock) return <>{entryCaption(entry)}</>;
  const rest = [entry.watched ? "Watched" : null, entryLabel(entry)].filter(Boolean).join(" · ");
  return (
    <>
      {/* Said whole, as the plain caption reads; drawn in parts. */}
      <span className="sr-only">{entryCaption(entry)}</span>
      <span aria-hidden="true" className="inline-flex max-w-full items-center gap-1">
        {/* A size up from the caption: seven dots in 12px were too faint to read. */}
        <span className="flex flex-none" style={{ fontSize: "1.35em" }}>
          <DotNumber value={clock[1] ?? ""} spoken={false} />
        </span>
        {clock[2] && <span className="flex-none">{clock[2]}</span>}
        {rest && <span className="min-w-0 truncate">· {rest}</span>}
      </span>
    </>
  );
}

function EntryCard({
  entry,
  onSelect,
  canMarkWatched,
  onMarkWatched,
  eager,
}: {
  entry: CalendarEntry;
  onSelect: (entry: CalendarEntry) => void;
  canMarkWatched: boolean;
  onMarkWatched: (entry: CalendarEntry) => void;
  eager: boolean;
}) {
  const { art, isBackdrop } = entryArt(entry);
  return (
    <LandscapeCard
      art={art}
      artIsBackdrop={isBackdrop}
      title={entry.seriesName}
      eyebrow={<EntryCaption entry={entry} />}
      badge={calendarEntryBadge(entry)}
      onOpen={() => onSelect(entry)}
      openLabel={`${entry.seriesName}, ${entrySpokenLabel(entry)}`}
      // The card's second action: mark this watched without opening the
      // title panel (#1129). LandscapeCard draws it as a check tick, named
      // in full for the screen reader, and folds it into the card's action
      // sheet on touch.
      action={
        canMarkWatched
          ? { label: markWatchedLabel(entry), onClick: () => onMarkWatched(entry), icon: "check" }
          : undefined
      }
      eager={eager}
      className="w-full"
    />
  );
}

/**
 * A row in the day list: the same art, small, beside the words. In a week
 * column (`stackFromSm`) the art sits over the words from `sm` up instead,
 * the column being too narrow for both side by side (#1315).
 */
function EntryRow({
  entry,
  onSelect,
  stackFromSm = false,
}: {
  entry: CalendarEntry;
  onSelect: (entry: CalendarEntry) => void;
  stackFromSm?: boolean;
}) {
  const { art, isBackdrop } = entryArt(entry);
  const badge = calendarEntryBadge(entry);
  return (
    <button
      type="button"
      onClick={() => onSelect(entry)}
      className={`flex w-full items-center gap-3 rounded-xl p-2 text-left transition-[background-color,transform] duration-base active:scale-[0.99] active:duration-fast hover:bg-[var(--surface)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset ${stackFromSm ? "sm:flex-col sm:items-stretch sm:gap-1.5 sm:p-1" : ""}`}
    >
      <div
        className={`w-24 flex-none overflow-hidden rounded-lg ${stackFromSm ? "sm:w-full" : ""}`}
        style={{ aspectRatio: "16 / 9", background: "var(--surface)" }}
      >
        <Poster
          src={art ?? undefined}
          alt=""
          className="h-full w-full"
          sizes="96px"
          variant={isBackdrop ? "backdrop" : "poster"}
        />
      </div>
      <div className="min-w-0 flex-1">
        <p className={`flex min-w-0 items-center gap-2 ${stackFromSm ? "sm:flex-wrap sm:gap-1" : ""}`}>
          <span className="truncate text-sm font-semibold" style={{ color: "var(--text)" }}>{entry.seriesName}</span>
          {badge && (
            <span className="flex-none rounded-full bg-accent-500 px-2 py-0.5 text-2xs font-semibold text-accent-on">
              {badge}
            </span>
          )}
        </p>
        <p className="meta-row mt-0.5 truncate" style={{ color: "var(--text-dim)" }}>{entryCaption(entry)}</p>
      </div>
    </button>
  );
}

/** Every entry on one day of the month grid. */
function DayEntriesModal({
  date,
  entries,
  onSelect,
  canMarkWatched,
  onMarkWatched,
  onClose,
}: {
  date: Date;
  entries: CalendarEntry[];
  onSelect: (entry: CalendarEntry) => void;
  canMarkWatched: (entry: CalendarEntry) => boolean;
  onMarkWatched: (entry: CalendarEntry) => void;
  onClose: () => void;
}) {
  const dialogRef = useFocusTrap<HTMLDivElement>();
  const { exiting, requestClose, onExitAnimationEnd } = useExitAnimation(onClose);
  useScrollLock();
  useEscapeKey(requestClose);
  const viewportStyle = useVisualViewport();

  return (
    <div
      className={`overlay-scrim overlay-fade fixed inset-0 z-overlay flex items-start justify-center p-4 sm:pt-[10vh] ${exiting ? "overlay-exit" : ""}`}
      style={viewportStyle}
      onClick={requestClose}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="calendar-day-modal-title"
        tabIndex={-1}
        inert={exiting}
        className={`glass-surface overlay-dialog flex max-h-full w-full max-w-md flex-col overflow-hidden rounded-3xl shadow-e3 ${exiting ? "overlay-exit" : ""}`}
        style={{ border: "1px solid var(--border)", background: "var(--bg-1)" }}
        onClick={(e) => e.stopPropagation()}
        onAnimationEnd={onExitAnimationEnd}
      >
        <div className="flex flex-none items-center justify-between border-b px-5 py-4" style={{ borderColor: "var(--border)" }}>
          <div className="min-w-0">
            <h2 id="calendar-day-modal-title" className={`truncate ${SECTION_TITLE}`} style={{ color: "var(--text)" }}>{longDate(date)}</h2>
            <p className="meta-row" style={{ color: "var(--text-mute)" }}>{countLabel(entries)}</p>
          </div>
          <button
            type="button"
            onClick={requestClose}
            aria-label="Close dialog"
            className="ml-3 rounded-lg p-1.5 hover:bg-[var(--surface)] hover:text-[var(--text)]"
            style={{ color: "var(--text-mute)" }}
          >
            <X className="h-5 w-5" />
          </button>
        </div>
        <div className="min-h-0 flex-auto space-y-1 overflow-y-auto px-3 py-3 sm:max-h-[60vh]">
          {entries.map((entry) => (
            // The tick is the row's sibling, not inside it: EntryRow is one
            // whole-row button, and a button cannot nest a button (#1129).
            <div key={entryKey(entry)} className="flex items-center gap-1">
              <div className="min-w-0 flex-1">
                <EntryRow entry={entry} onSelect={onSelect} />
              </div>
              {canMarkWatched(entry) && (
                <button
                  type="button"
                  onClick={() => onMarkWatched(entry)}
                  aria-label={markWatchedLabel(entry)}
                  className="tap-target flex flex-none items-center justify-center rounded-full hover:bg-[var(--surface)] hover:text-[var(--text)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
                  style={{ color: "var(--text-mute)" }}
                >
                  <Check className="h-5 w-5" />
                </button>
              )}
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}

type Bucket = { label: string; days: { date: Date; label: string; entries: CalendarEntry[] }[] };

/**
 * The agenda's grouping: Today, Tomorrow, the rest of the coming week, and
 * Later. Today and Tomorrow are one day each and need no day label under them;
 * the other two hold several days and label each.
 */
function bucketFor(diff: number): string {
  if (diff <= 0) return "Today";
  if (diff === 1) return "Tomorrow";
  if (diff < 7) return "This week";
  return "Later";
}

/**
 * The calendar page: what is coming up, as an agenda of artwork over a chosen
 * range or as a month of posters, opening the title panel on selection.
 */
export function CalendarPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const viewParam = searchParams.get("view");
  const view: ViewMode = viewParam === "month" || viewParam === "week" ? viewParam : "agenda";
  const agendaDays = parseRange(searchParams.get("days"));
  // `?type=movie` / `?type=series` narrow both views to one kind of entry.
  // Only the two values the filter knows are read; anything else is All, the
  // way a `days` the ranges do not include reads as the default one.
  const typeParam = searchParams.get("type");
  const entryFilter: EntryFilter = typeParam === "movie" || typeParam === "series" ? typeParam : "all";
  // The day list is `?day=YYYY-MM-DD`, pushed on open, so Back closes it, a
  // reload reopens it, and a title opened from it returns to it (#1075).
  const dayParam = useHistoryParam(DAY_PARAM);
  const openDay = parseDayParam(dayParam.value);
  const [error, setError] = useState<string | null>(null);
  const { openTitle, current: openTitleRef } = useTitlePanel();

  // Re-read at midnight rather than frozen at mount: a tab left open overnight
  // labelled tomorrow's episodes "Today" and highlighted the wrong grid cell.
  const now = useClockBoundary();
  const today = useMemo(() => startOfDay(now), [now]);
  const compact = useMediaQuery(COMPACT_QUERY);
  const { showToast } = useToast();

  // Weeks begin where the reader's locale says — or where they chose in
  // Settings → Appearance, which is device-local and read here live, so
  // changing it re-renders the grid without a reload (#1127).
  const weekStart = firstDayOfWeek(useWeekStartOverride());

  // The month grid pages a year either way — as far as the API will answer —
  // and a URL naming a month outside that opens on the nearest one inside it.
  const earliestMonth = addMonths(startOfMonth(today), -MONTHS_EACH_WAY);
  const latestMonth = addMonths(startOfMonth(today), MONTHS_EACH_WAY);
  const requestedMonth = parseMonthParam(searchParams.get("month")) ?? startOfMonth(today);
  const monthCursor =
    requestedMonth.getTime() < earliestMonth.getTime()
      ? earliestMonth
      : requestedMonth.getTime() > latestMonth.getTime()
        ? latestMonth
        : requestedMonth;

  // The week on screen (#1315): `?week=YYYY-MM-DD`, its first day. A date
  // that isn't one is read as the week it falls in, so a link made before the
  // reader changed their first day of the week still opens on that week. It
  // pages as far as the month grid does.
  const thisWeek = startOfWeek(today, weekStart);
  const earliestWeek = startOfWeek(earliestMonth, weekStart);
  const latestWeek = startOfWeek(new Date(latestMonth.getFullYear(), latestMonth.getMonth() + 1, 0), weekStart);
  const requestedWeek = startOfWeek(parseDayParam(searchParams.get("week")) ?? today, weekStart);
  const weekCursor =
    requestedWeek.getTime() < earliestWeek.getTime()
      ? earliestWeek
      : requestedWeek.getTime() > latestWeek.getTime()
        ? latestWeek
        : requestedWeek;
  const weekKey = dateKey(weekCursor);

  const setParams = useCallback(
    (changes: Record<string, string | null>) =>
      setSearchParams(
        (prev) => {
          const params = new URLSearchParams(prev);
          for (const [key, value] of Object.entries(changes)) {
            if (value === null) params.delete(key);
            else params.set(key, value);
          }
          return params;
        },
        // Flicking between views and ranges is one act of looking; Back should
        // leave the calendar, not walk back through every toggle.
        { replace: true }
      ),
    [setSearchParams]
  );

  // The day list belongs to one month cell; leaving that grid — by paging
  // months or switching view — leaves it behind too.
  const setView = (next: ViewMode) => setParams({ view: next === "agenda" ? null : next, [DAY_PARAM]: null });
  const setRange = (next: AgendaRange) => setParams({ days: next === DEFAULT_RANGE ? null : `${next}` });
  const setType = (next: EntryFilter) => setParams({ type: next === "all" ? null : next });
  const setMonth = (next: Date) =>
    setParams({ month: next.getTime() === startOfMonth(today).getTime() ? null : monthParam(next), [DAY_PARAM]: null });
  const setWeek = (next: Date) => setParams({ week: next.getTime() === thisWeek.getTime() ? null : dateKey(next) });

  // The question asked of the API. The agenda is the selected range from
  // today. A month is that month with a day of margin either side: the API
  // windows by the *dated* day, and an episode dated the 31st that airs at
  // 01:00 UTC belongs on the 1st for a reader in Europe — without the margin
  // neither month would show it. The grid draws only the month's own days.
  const monthKey = monthParam(monthCursor);
  // The agenda sends the reader's own date too (see `agendaWindow`): left to
  // the server, "today" began at UTC midnight and evening viewers west of UTC
  // lost tonight's episodes.
  // A week is asked for the same way as a month: its seven days and one of
  // margin either side (#1315).
  const agenda = agendaWindow(agendaDays, today);
  const queryStart =
    view === "month"
      ? dateKey(new Date(monthCursor.getFullYear(), monthCursor.getMonth(), 0))
      : view === "week"
        ? dateKey(addDays(weekCursor, -1))
        : agenda.start;
  const queryDays =
    view === "month"
      ? new Date(monthCursor.getFullYear(), monthCursor.getMonth() + 1, 0).getDate() + 2
      : view === "week"
        ? 9
        : agenda.days;

  // Keyed by the question, because seeding one window's answer into another's
  // view would paint the wrong thing for a frame. The agenda's question
  // includes the day it starts on: across midnight the same range is a new
  // window, and a fresh answer for yesterday's must not stand in for it.
  const [entries, setEntries, entriesMeta] = useCachedState<CalendarEntry[]>(
    view === "month"
      ? `calendar:entries:month:${queryStart}`
      : view === "week"
        ? `calendar:entries:week:${queryStart}`
        : calendarAgendaCacheKey(agendaDays, today),
    []
  );
  const [loading, setLoading] = useState(!entriesMeta.hadCachedValue);

  // The week behind, for "Aired, not watched" (#1313): its own window, from a
  // week ago to today, under its own key. It is asked only for the agenda and
  // never stands in the agenda's way: a failure leaves whatever the section
  // last had (nothing, on a first load), and an empty section isn't drawn.
  const pastStart = dateKey(new Date(today.getFullYear(), today.getMonth(), today.getDate() - PAST_DAYS));
  const [pastEntries, setPastEntries, pastMeta] = useCachedState<CalendarEntry[]>(
    `calendar:entries:past:${pastStart}`,
    []
  );
  const [showAllPast, setShowAllPast] = useState(false);
  const latestPastLoad = useRef(0);
  const loadPast = useCallback(async () => {
    const request = ++latestPastLoad.current;
    try {
      // A day of margin, as `agendaWindow` has: through today, whose earlier
      // airings count as aired.
      const res = await api.getCalendar(PAST_DAYS + 1, pastStart);
      if (request === latestPastLoad.current) setPastEntries(res.calendar);
    } catch {
      // Quiet on purpose: the section is a convenience over the agenda, and a
      // banner for it would read as the calendar failing.
    }
  }, [pastStart, setPastEntries]);

  const atEarliestWeek = weekCursor.getTime() <= earliestWeek.getTime();
  const atLatestWeek = weekCursor.getTime() >= latestWeek.getTime();
  const atEarliestMonth = monthCursor.getTime() <= earliestMonth.getTime();
  const atLatestMonth = monthCursor.getTime() >= latestMonth.getTime();
  const pastMonth = monthCursor.getTime() < startOfMonth(today).getTime();

  // Paging months or flicking ranges quickly puts several requests in flight,
  // and they can land out of order. Only the newest may touch the page: an
  // older one finishing last would paint the previous window's entries under
  // this one's header, and file them under this window's cache key.
  const latestLoad = useRef(0);
  // The window the page last had a real answer for. A quiet refresh can only
  // leave "what is there" when something is: one that supersedes a first load
  // still out, and fails with it, has nothing to fall back on but the error.
  const answeredWindow = useRef<string | null>(null);
  const load = useCallback(async (days: number, start: string | undefined, quiet = false) => {
    const request = ++latestLoad.current;
    const isCurrent = () => request === latestLoad.current;
    const windowKey = `${days}|${start ?? ""}`;
    // Quiet is a refresh of a window already on screen: no skeleton over it,
    // and a failure leaves what is there rather than replacing it.
    if (!quiet) {
      setLoading(true);
      setError(null);
    }
    try {
      const res = await api.getCalendar(days, start);
      if (isCurrent()) {
        setEntries(res.calendar);
        // Quiet or not: an answer that landed is the page now, and an earlier
        // failure's message would stand over it (or over its empty state).
        setError(null);
        answeredWindow.current = windowKey;
      }
    } catch (err) {
      if (isCurrent() && (!quiet || answeredWindow.current !== windowKey)) {
        setError(userMessage(err, "Failed to load calendar"));
      }
    } finally {
      if (isCurrent()) setLoading(false);
    }
    // `setEntries` is bound to the current day range's cache key, so it has to
    // be a dependency — capturing the first range's setter would file every
    // later range's results under the wrong key.
  }, [setEntries]);

  // Whether an entry can be marked watched where it sits (#1129): aired, not
  // already watched. Bound to the live clock, so a tick that midnight turns
  // future falls away without a reload.
  const canMarkWatched = useCallback(
    (entry: CalendarEntry) => entryCanMarkWatched(entry, today, now),
    [today, now]
  );

  /**
   * The tick's press (#1129). The entry flips on screen first — the reader
   * pressed it; the round trip is not the point — and reverts with a word if
   * the write fails. The toast's Undo is the one from "mark next episode":
   * bound to the profile the mark was made on, because the toast outlives the
   * page and a DELETE sent under whichever profile is active when it is
   * pressed would take the wrong watch away. A quiet refresh follows every
   * landed write, so the badges and the rest of the window agree with the
   * server; `markWatchStateStale` tells the other surfaces — the Shelf, a
   * season list — to re-read too.
   */
  const handleMarkWatched = (entry: CalendarEntry) => {
    const key = entryKey(entry);
    const { seriesImdbId: imdbId, seriesName: name, kind, season, episode: episodeNumber } = entry;
    // The entry can be in both windows, the agenda's Today and "Aired, not
    // watched" (#1313), so a flip is made in both: ticked, it leaves the
    // section; undone, it comes back.
    const setWatched = (value: boolean) => {
      const flip = (prev: CalendarEntry[]) =>
        prev.map((candidate) => (entryKey(candidate) === key ? { ...candidate, watched: value } : candidate));
      setEntries(flip);
      setPastEntries(flip);
    };
    const profileId = runtimeConfig.getProfileId();
    const settled = () => {
      markWatchStateStale();
      void load(queryDays, queryStart, true);
      if (view === "agenda") void loadPast();
    };
    const revert = (err: unknown) => {
      setWatched(false);
      showToast(userMessage(err, "Couldn't mark that watched"), "error");
    };
    setWatched(true);

    if (kind === "movie") {
      const undo = (eventId: string) => () => {
        if (runtimeConfig.getProfileId() !== profileId) {
          showToast(`Couldn't undo: ${name} was marked on another profile`, "error");
          return;
        }
        setWatched(false);
        void api
          .deleteWatchEvent(eventId)
          .then(settled)
          .catch((err: unknown) => {
            showToast(userMessage(err, `Couldn't unmark ${name}`), "error");
            settled();
          });
      };
      void api
        .logWatch({ type: "movie", imdbId, watchedAt: now.toISOString() })
        .then(({ watchEvent }) => {
          showToast(`Marked ${name} watched`, "success", { action: { label: "Undo", onAction: undo(watchEvent.id) } });
          settled();
        })
        .catch(revert);
    } else if (season != null && episodeNumber != null) {
      // "S2 E2", not "S2 E2 · The Name" — the toast names what was marked in
      // the same words the mark-next-episode toast does.
      const label = entryLabel(entry, { withName: false });
      const undo = () => {
        if (runtimeConfig.getProfileId() !== profileId) {
          showToast(`Couldn't undo: ${label} of ${name} was marked on another profile`, "error");
          return;
        }
        setWatched(false);
        void api
          .unmarkEpisodeWatched(imdbId, season, episodeNumber)
          .then(settled)
          .catch((err: unknown) => {
            showToast(userMessage(err, `Couldn't unmark ${label}`), "error");
            settled();
          });
      };
      void api
        .markEpisodeWatched(imdbId, season, episodeNumber)
        .then(() => {
          showToast(`Marked ${label} of ${name}`, "success", { action: { label: "Undo", onAction: undo } });
          settled();
        })
        .catch(revert);
    }
  };

  // `today` is a dependency for the agenda, whose window starts today and so
  // moves at midnight without the range changing.
  //
  // A window answered moments ago — by this page, or by the nav link's warm-up
  // (utils/routePrefetch) — is not asked again (#976).
  const { isFresh: entriesFresh, hadCachedValue: entriesCached } = entriesMeta;
  useEffect(() => {
    if (entriesFresh()) {
      // Supersede anything still in flight for a window just left.
      latestLoad.current++;
      answeredWindow.current = `${queryDays}|${queryStart}`;
      setLoading(false);
      setError(null);
      return;
    }
    // A window the cache still holds stays on screen while it is asked again:
    // a revisit, a month paged back to, the month across midnight. The
    // skeleton is for a window with nothing to show yet (#1088).
    if (entriesCached) {
      setLoading(false);
      void load(queryDays, queryStart, true);
      return;
    }
    void load(queryDays, queryStart);
  }, [queryDays, queryStart, today, load, entriesFresh, entriesCached]);

  // The week behind, beside the agenda only. Asked after the agenda's own
  // window, and not again while its answer is fresh.
  const { isFresh: pastFresh } = pastMeta;
  useEffect(() => {
    if (view !== "agenda" || pastFresh()) return;
    void loadPast();
  }, [view, loadPast, pastFresh]);

  // An episode logged or unticked in the title panel changes its entry's
  // watched tick, which the window on screen was answered without (#993).
  useOnTitleClose(({ wrote }) => {
    if (!wrote) return;
    void load(queryDays, queryStart, true);
    if (view === "agenda") void loadPast();
  });

  // What the kind filter leaves, ahead of both views: the agenda's buckets
  // and the month's per-day map read this one list, so the cards, the day
  // lists and the counts follow the choice together. The window's answer
  // already holds both kinds — the question was asked without regard to
  // type — so the choice asks nothing further of the API (#1314).
  const filteredEntries = useMemo(
    () => (entryFilter === "all" ? entries : entries.filter((entry) => matchesFilter(entry, entryFilter))),
    [entries, entryFilter]
  );

  // "Aired, not watched" (#1313): the last week's entries that have aired
  // (a day before today, or today at an instant already past) and are not
  // watched, under the same kind filter as the agenda. Newest first: last
  // night's episode is the one most likely to be wanted.
  const airedUnwatched = useMemo(() => {
    const earliest = new Date(today.getFullYear(), today.getMonth(), today.getDate() - PAST_DAYS).getTime();
    return pastEntries
      .filter((entry) => !entry.watched && matchesFilter(entry, entryFilter))
      .flatMap((entry) => {
        const day = calendarEntryDay(entry).getTime();
        if (Number.isNaN(day) || day < earliest || day > today.getTime()) return [];
        const at = entry.airsAt ? new Date(entry.airsAt).getTime() : NaN;
        // Today counts only once its instant has passed; a day-only entry
        // dated today is still the agenda's.
        if (day === today.getTime() && !(at <= now.getTime())) return [];
        return [{ entry, time: Number.isNaN(at) ? day : at }];
      })
      .sort((a, b) => b.time - a.time)
      .map(({ entry }) => entry);
  }, [pastEntries, entryFilter, today, now]);
  const airedShown = showAllPast ? airedUnwatched : airedUnwatched.slice(0, PAST_SHOWN);

  const entriesByDate = useMemo(() => {
    const map = new Map<string, CalendarEntry[]>();
    for (const entry of filteredEntries) {
      const key = dateKey(calendarEntryDay(entry));
      const list = map.get(key);
      if (list) list.push(entry);
      else map.set(key, [entry]);
    }
    return map;
  }, [filteredEntries]);

  const lastAgendaDay = agendaDays - 1;
  const buckets = useMemo(() => {
    // By local day, then by time within it: the order the API sent is by
    // dated day, and an instant can move an entry across midnight.
    const sorted = [...filteredEntries]
      .map((entry) => ({ entry, date: calendarEntryDay(entry) }))
      .sort((a, b) => a.date.getTime() - b.date.getTime() || (a.entry.airsAt ?? "").localeCompare(b.entry.airsAt ?? ""));
    const result: Bucket[] = [];
    for (const { entry, date } of sorted) {
      // An entry dated today whose instant was yesterday evening here has
      // already aired; the agenda is what is still to come.
      const diff = dayDiff(date, today);
      // The request runs a day past the range (see `agendaWindow`) so an entry that moves across
      // midnight here isn't lost; what lands past the range's last day isn't shown.
      if (diff < 0 || diff > lastAgendaDay) continue;
      const label = bucketFor(diff);
      let bucket = result[result.length - 1];
      if (!bucket || bucket.label !== label) {
        bucket = { label, days: [] };
        result.push(bucket);
      }
      const key = dateKey(date);
      const day = bucket.days[bucket.days.length - 1];
      if (day && dateKey(day.date) === key) day.entries.push(entry);
      else bucket.days.push({ date, label: longDate(date), entries: [entry] });
    }
    return result;
  }, [filteredEntries, today, lastAgendaDay]);

  // The week view's seven days, each with its entries in airing order: the
  // per-day map is by local day already, and under the kind filter (#1315).
  const weekDays = useMemo(
    () =>
      Array.from({ length: 7 }, (_, i) => {
        const date = addDays(weekCursor, i);
        const dayEntries = [...(entriesByDate.get(dateKey(date)) ?? [])].sort((a, b) =>
          (a.airsAt ?? "").localeCompare(b.airsAt ?? "")
        );
        return { date, entries: dayEntries };
      }),
    // Keyed on the week's string, as the month grid is on its month's.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [weekKey, entriesByDate]
  );

  const monthWeeks = useMemo(() => {
    const first = monthCursor;
    // The grid begins on the week-start day on or before the 1st, and ends on
    // the week-start day on or after the month's last day — wherever that
    // day falls, per the locale or the reader's choice (#1127).
    const gridStart = startOfWeek(first, weekStart);
    const lastDayOfMonth = new Date(first.getFullYear(), first.getMonth() + 1, 0);
    const gridEnd = new Date(lastDayOfMonth);
    gridEnd.setDate(gridEnd.getDate() + ((weekStart - gridEnd.getDay() + 7) % 7));

    const weeks: Date[][] = [];
    const cursor = new Date(gridStart);
    while (cursor <= gridEnd) {
      const week: Date[] = [];
      for (let d = 0; d < 7; d++) {
        week.push(new Date(cursor));
        cursor.setDate(cursor.getDate() + 1);
      }
      weeks.push(week);
    }
    return weeks;
    // Keyed on the month's string so a fresh Date for the same month (one per
    // render, from the URL) doesn't rebuild the grid.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [monthKey, weekStart]);

  const handleSelect = (entry: CalendarEntry) => openTitle(toSearchResult(entry));
  const retry = () => void load(queryDays, queryStart);
  const monthTitle = monthCursor.toLocaleDateString(undefined, { month: "long", year: "numeric" });
  // "2–8 Dec", in the reader's own order; with the year once it isn't this one.
  const weekEnd = addDays(weekCursor, 6);
  const weekTitle = new Intl.DateTimeFormat(undefined, {
    month: "short",
    day: "numeric",
    ...(weekCursor.getFullYear() !== today.getFullYear() || weekEnd.getFullYear() !== today.getFullYear()
      ? { year: "numeric" as const }
      : {}),
  }).formatRange(weekCursor, weekEnd);
  const thumbsPerCell = compact ? MONTH_CELL_THUMBS_COMPACT : MONTH_CELL_THUMBS;
  let cardIndex = 0;

  return (
    <PageFrame className="space-y-6">
      <PageHeader
        title="Calendar"
        actions={
          <>
            {/* The view control is the page's own tool; the Subscribe link is
                the way to the iCal feed from the calendar itself, which used
                to require knowing it lived in Settings (#1128). The feed's
                address is per-profile, so the link goes to its settings
                section rather than copying the address here. */}
            <SegmentedControl label="Calendar view" options={VIEW_OPTIONS} value={view} onChange={setView} className="w-56" />
            <Link to="/settings?section=calendar-feed" className="btn-secondary btn-sm">
              <CalendarPlus size={14} /> Subscribe
            </Link>
          </>
        }
      />

      {/* A failure over entries still on screen (the cache, or a month that
          loaded) is a banner above them. A failed agenda with nothing to show
          is the error card below, in place of "Nothing coming up", which would
          claim an empty calendar it never read (#1126). */}
      {error && !(view === "agenda" && buckets.length === 0) && (
        <LoadErrorBanner className="" message={error} onRetry={retry} />
      )}

      {/* Which entries are on screen, over both views: beside the agenda's
          range control, above the month grid. It narrows the one answer the
          window already holds — the question was asked without regard to
          kind — so flicking between them asks nothing further (#1314). */}
      <div className="flex flex-wrap items-center gap-2">
        <SegmentedControl
          label="Show"
          options={TYPE_OPTIONS}
          value={entryFilter}
          onChange={setType}
          className="w-full sm:w-56"
        />
        {view === "agenda" && (
          <SegmentedControl
            label="How far ahead"
            options={RANGE_OPTIONS}
            value={`${agendaDays}`}
            onChange={(next) => setRange(parseRange(next))}
            className="w-full sm:w-60"
          />
        )}
      </div>

      {view === "agenda" ? (
        <>
          {/* Above the first bucket, and only when there is something in it
              (#1313). Its cards are the agenda's, tick and all. */}
          {airedUnwatched.length > 0 && (
            <section aria-labelledby="calendar-aired-unwatched" className="space-y-3">
              <h2 id="calendar-aired-unwatched" className={SECTION_TITLE} style={{ color: "var(--text)" }}>
                Aired, not watched
              </h2>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
                {airedShown.map((entry) => (
                  <EntryCard
                    key={entryKey(entry)}
                    entry={entry}
                    onSelect={handleSelect}
                    canMarkWatched={canMarkWatched(entry)}
                    onMarkWatched={handleMarkWatched}
                    eager={cardIndex++ < 4}
                  />
                ))}
              </div>
              {airedUnwatched.length > PAST_SHOWN && (
                <button
                  type="button"
                  onClick={() => setShowAllPast((all) => !all)}
                  aria-expanded={showAllPast}
                  className="btn-secondary btn-sm"
                >
                  {showAllPast ? "Show fewer" : `Show all ${airedUnwatched.length}`}
                </button>
              )}
            </section>
          )}
          {loading ? (
            <div aria-busy="true" className="space-y-3">
              <div className="skeleton h-6 w-24 rounded" aria-hidden="true" />
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4" aria-hidden="true">
                {Array.from({ length: 4 }).map((_, i) => (
                  <div key={i} className="skeleton aspect-video rounded-2xl" />
                ))}
              </div>
            </div>
          ) : buckets.length === 0 && error ? (
            <SectionError variant="page" message={error} onRetry={retry} />
          ) : buckets.length === 0 ? (
            // A filter that empties the agenda names the kind that is missing
            // rather than claiming nothing is coming: the other kind's
            // entries are one click back to All away (#1314).
            <EmptyState
              title={
                entryFilter === "movie"
                  ? "No films in this range"
                  : entryFilter === "series"
                    ? "No shows in this range"
                    : "Nothing coming up"
              }
              action={
                entryFilter === "all" ? (
                  <Link to="/search" className={EMPTY_STATE_ACTION}>Find something to follow &rarr;</Link>
                ) : undefined
              }
            >
              {entryFilter === "movie"
                ? `No film on your watchlist is released in the next ${agendaDays} days.`
                : entryFilter === "series"
                  ? `Nothing from the series you are watching, or the shows on your watchlist, airs in the next ${agendaDays} days.`
                  : `Nothing in the next ${agendaDays} days. The calendar follows the series you are watching, and the films and shows on your watchlist.`}
            </EmptyState>
          ) : (
            <div className="space-y-8">
              {buckets.map((bucket) => {
                const singleDay = bucket.label === "Today" || bucket.label === "Tomorrow";
                return (
                  <section key={bucket.label} aria-label={bucket.label} className="space-y-3">
                    <h2 className={SECTION_TITLE} style={{ color: "var(--text)" }}>
                      {bucket.label}
                      {singleDay && bucket.days[0] && (
                        <span className="meta ml-2 font-normal" style={{ color: "var(--text-mute)" }}>
                          {bucket.days[0].date.toLocaleDateString(undefined, { weekday: "short", month: "short", day: "numeric" })}
                        </span>
                      )}
                    </h2>
                    {/* A week and later as two columns of days from `lg`: a day
                        usually holds one or two things, and one column of them
                        left most of a wide screen empty. Today and Tomorrow are
                        one day each, so their cards take the whole row. */}
                    <div className={singleDay ? "" : "grid gap-x-8 gap-y-5 lg:grid-cols-2"}>
                      {bucket.days.map((day) => (
                        <div key={dateKey(day.date)} className="min-w-0 space-y-2">
                          {!singleDay && (
                            <h3 className={KICKER} style={{ color: "var(--text-mute)" }}>{day.label}</h3>
                          )}
                          <div
                            className={
                              singleDay
                                ? "grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4"
                                : "grid grid-cols-1 gap-3 sm:grid-cols-2"
                            }
                          >
                            {day.entries.map((entry) => (
                              <EntryCard
                                key={entryKey(entry)}
                                entry={entry}
                                onSelect={handleSelect}
                                canMarkWatched={canMarkWatched(entry)}
                                onMarkWatched={handleMarkWatched}
                                eager={cardIndex++ < 4}
                              />
                            ))}
                          </div>
                        </div>
                      ))}
                    </div>
                  </section>
                );
              })}
            </div>
          )}
        </>
      ) : view === "week" ? (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                disabled={atEarliestWeek}
                onClick={() => setWeek(addDays(weekCursor, -7))}
                aria-label="Previous week"
                aria-describedby={atEarliestWeek ? "calendar-range-note" : undefined}
                className="flex h-8 w-8 items-center justify-center rounded-lg transition-colors hover:bg-[var(--surface-strong)] disabled:cursor-not-allowed disabled:opacity-40 disabled:hover:bg-transparent"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                <ChevronLeft className="h-4 w-4" />
              </button>
              <button
                type="button"
                disabled={atLatestWeek}
                onClick={() => setWeek(addDays(weekCursor, 7))}
                aria-label="Next week"
                aria-describedby={atLatestWeek ? "calendar-range-note" : undefined}
                className="flex h-8 w-8 items-center justify-center rounded-lg transition-colors hover:bg-[var(--surface-strong)] disabled:cursor-not-allowed disabled:opacity-40 disabled:hover:bg-transparent"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                <ChevronRight className="h-4 w-4" />
              </button>
              <button
                type="button"
                onClick={() => setWeek(thisWeek)}
                className="ml-1 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors hover:bg-[var(--surface-strong)]"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                This week
              </button>
            </div>
            <h2 className={SECTION_TITLE} style={{ color: "var(--text)" }}>{weekTitle}</h2>
          </div>

          {(atEarliestWeek || atLatestWeek) && (
            <p id="calendar-range-note" className="-mt-3 text-xs" style={{ color: "var(--text-mute)" }}>
              The calendar reaches a year either way from this month.
            </p>
          )}

          {/* Seven columns from `sm` up; below it the same seven days stack,
              one under another, so a phone never scrolls sideways. One list
              either way: the order is the week's whatever the layout. */}
          {loading ? (
            <div aria-busy="true" className="grid grid-cols-1 gap-3 sm:grid-cols-7">
              {Array.from({ length: 7 }).map((_, i) => (
                <div key={i} className="skeleton h-24 rounded-xl sm:h-48" aria-hidden="true" />
              ))}
            </div>
          ) : (
            <ol aria-label={`The week of ${weekTitle}`} className="grid grid-cols-1 gap-x-2 gap-y-4 sm:grid-cols-7">
              {weekDays.map(({ date, entries: dayEntries }) => {
                const isToday = date.getTime() === today.getTime();
                return (
                  <li key={dateKey(date)} className="min-w-0 space-y-1.5">
                    <h3 className="flex items-baseline gap-1.5 sm:flex-col sm:items-center sm:gap-0.5 sm:pb-1" style={{ borderBottom: "1px solid var(--border)" }}>
                      <span className="sr-only">{longDate(date)}{isToday ? " (today)" : ""}</span>
                      <span aria-hidden="true" className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>
                        {date.toLocaleDateString(undefined, { weekday: "short" })}
                      </span>
                      <span
                        aria-hidden="true"
                        className={`meta mb-1 inline-flex h-6 min-w-6 items-center justify-center rounded-full px-1 font-semibold ${isToday ? "bg-accent-500 text-accent-on" : ""}`}
                        style={isToday ? undefined : { color: "var(--text)" }}
                      >
                        {date.getDate()}
                      </span>
                    </h3>
                    {dayEntries.length === 0 ? (
                      <p className="meta px-1 sm:text-center" style={{ color: "var(--text-mute)" }}>Nothing</p>
                    ) : (
                      dayEntries.map((entry) => (
                        <EntryRow key={entryKey(entry)} entry={entry} onSelect={handleSelect} stackFromSm />
                      ))
                    )}
                  </li>
                );
              })}
            </ol>
          )}
        </>
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                disabled={atEarliestMonth}
                onClick={() => setMonth(addMonths(monthCursor, -1))}
                aria-label="Previous month"
                aria-describedby={atEarliestMonth ? "calendar-range-note" : undefined}
                className="flex h-8 w-8 items-center justify-center rounded-lg transition-colors hover:bg-[var(--surface-strong)] disabled:cursor-not-allowed disabled:opacity-40 disabled:hover:bg-transparent"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                <ChevronLeft className="h-4 w-4" />
              </button>
              <button
                type="button"
                disabled={atLatestMonth}
                onClick={() => setMonth(addMonths(monthCursor, 1))}
                aria-label="Next month"
                aria-describedby={atLatestMonth ? "calendar-range-note" : undefined}
                className="flex h-8 w-8 items-center justify-center rounded-lg transition-colors hover:bg-[var(--surface-strong)] disabled:cursor-not-allowed disabled:opacity-40 disabled:hover:bg-transparent"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                <ChevronRight className="h-4 w-4" />
              </button>
              <button
                type="button"
                onClick={() => setMonth(startOfMonth(today))}
                className="ml-1 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors hover:bg-[var(--surface-strong)]"
                style={{ border: "1px solid var(--border)", color: "var(--text-dim)" }}
              >
                Today
              </button>
            </div>
            <h2 className={SECTION_TITLE} style={{ color: "var(--text)" }}>{monthTitle}</h2>
          </div>

          {(atEarliestMonth || atLatestMonth) && (
            <p id="calendar-range-note" className="-mt-3 text-xs" style={{ color: "var(--text-mute)" }}>
              The calendar reaches a year either way from this month.
            </p>
          )}

          {/* Table roles rather than a <table>: a real grid of rows and
              columns, so a screen reader can tell which 12 a cell is, while the
              CSS grid stays as it is. `table` rather than `grid`, which would
              owe arrow-key cell navigation. */}
          {pastMonth && !loading && !entries.some((e) => sameMonth(calendarEntryDay(e), monthCursor)) ? (
            <EmptyState title={`Nothing aired in ${monthTitle}`}>
              Nothing from the series you are watching, or the films and shows on your watchlist, came out this month.
            </EmptyState>
          ) : (
            <div
              className="overflow-hidden rounded-2xl"
              style={{ border: "1px solid var(--border)" }}
              role={loading ? undefined : "table"}
              aria-label={loading ? undefined : `What's coming in ${monthTitle}`}
            >
              <div role={loading ? undefined : "rowgroup"} style={{ borderBottom: "1px solid var(--border)" }}>
                <div className="grid grid-cols-7" role={loading ? undefined : "row"}>
                  {weekdayHeaders(weekStart).map(({ label, full }) => (
                    <div
                      key={label}
                      role={loading ? undefined : "columnheader"}
                      aria-label={full}
                      className={`px-1 py-2 text-center ${MICRO_LABEL}`}
                      style={{ color: "var(--text-mute)" }}
                    >
                      {compact ? label.charAt(0) : label}
                    </div>
                  ))}
                </div>
              </div>
              {loading ? (
                <div className="p-4" aria-busy="true">
                  <div className="skeleton h-80 rounded-lg" aria-hidden="true" />
                </div>
              ) : (
                <div role="rowgroup">
                  {monthWeeks.map((week, wi) => (
                    <div key={wi} role="row" className="grid grid-cols-7" style={{ borderTop: wi > 0 ? "1px solid var(--border)" : undefined }}>
                      {week.map((day) => {
                        const inMonth = day.getMonth() === monthCursor.getMonth();
                        const isToday = startOfDay(day).getTime() === today.getTime();
                        const dayEntries = inMonth ? entriesByDate.get(dateKey(day)) ?? [] : [];
                        const shown = dayEntries.slice(0, thumbsPerCell);
                        const more = dayEntries.length - shown.length;
                        const dateLabel = day.toLocaleDateString(undefined, {
                          weekday: "long",
                          month: "long",
                          day: "numeric",
                          year: "numeric",
                        });
                        const number = (
                          <span
                            aria-hidden="true"
                            className={`meta inline-flex h-5 min-w-5 items-center justify-center rounded-full px-1 font-semibold ${isToday ? "bg-accent-500 text-accent-on" : ""}`}
                            style={isToday ? undefined : { color: "var(--text-mute)" }}
                          >
                            {day.getDate()}
                          </span>
                        );
                        return (
                          <div
                            key={day.toISOString()}
                            role="cell"
                            className="min-h-[5.5rem] sm:min-h-[8rem]"
                            style={{
                              borderLeft: "1px solid var(--border)",
                              background: inMonth ? undefined : "var(--surface)",
                              opacity: inMonth ? 1 : 0.5,
                            }}
                          >
                            {dayEntries.length === 0 ? (
                              <div className="flex flex-col items-start p-1.5">
                                <span className="sr-only">{dateLabel}{isToday ? " (today)" : ""}</span>
                                {number}
                              </div>
                            ) : (
                              /* The whole day is the target: a tap opens its
                                 list, where each entry is a row big enough to
                                 hit. Posters at 40px are a picture of the day,
                                 not a row of buttons. */
                              <button
                                type="button"
                                onClick={() => dayParam.open(dateKey(day))}
                                aria-label={`${dateLabel}${isToday ? " (today)" : ""}: ${countLabel(dayEntries)}${watchedNote(dayEntries)}${badgeNote(dayEntries)}`}
                                className="flex h-full w-full flex-col items-start p-1.5 text-left transition-colors hover:bg-[var(--surface)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-visible:ring-inset"
                              >
                                {number}
                                <span className="mt-1.5 flex flex-wrap items-end gap-1" aria-hidden="true">
                                  {shown.map((entry) => (
                                    <span
                                      key={entryKey(entry)}
                                      className="relative block w-8 flex-none overflow-hidden rounded sm:w-10"
                                      style={{ aspectRatio: "2 / 3", background: "var(--surface-strong)", boxShadow: "0 0 0 1px var(--border)" }}
                                      data-watched={entry.watched ? "" : undefined}
                                    >
                                      <Poster
                                        src={entry.poster ?? undefined}
                                        alt=""
                                        className={`h-full w-full ${entry.watched ? "opacity-45" : ""}`}
                                        sizes="40px"
                                      />
                                      {/* Seen already: the poster steps back and
                                          carries a tick, so a past month reads
                                          as what you caught and what you missed. */}
                                      {/* A premiere or finale: an accent strip
                                          along the poster's foot. A word won't
                                          fit at 40px; the day's name says it. */}
                                      {calendarEntryBadge(entry) && (
                                        <span
                                          className="absolute inset-x-0 bottom-0 h-1 bg-accent-500"
                                          data-badge={calendarEntryBadge(entry) ?? undefined}
                                        />
                                      )}
                                      {entry.watched && (
                                        <span className="absolute inset-0 flex items-center justify-center">
                                          <Check className="h-4 w-4 text-white drop-shadow" strokeWidth={3} />
                                        </span>
                                      )}
                                    </span>
                                  ))}
                                  {more > 0 && (
                                    <span className="meta font-semibold" style={{ color: "var(--text-mute)" }}>+{more}</span>
                                  )}
                                </span>
                              </button>
                            )}
                          </div>
                        );
                      })}
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}
        </>
      )}

      {/* Under a title opened from it, which takes the screen; closing the
          title, or Back, brings the list back with it. */}
      {openDay && !openTitleRef && (
        <DayEntriesModal
          key={dateKey(openDay)}
          date={openDay}
          entries={entriesByDate.get(dateKey(openDay)) ?? []}
          canMarkWatched={canMarkWatched}
          onMarkWatched={handleMarkWatched}
          // One overlay at a time: the detail panel takes the day list's
          // place rather than stacking on top of it. `?day=` stays in the
          // address under `?title=`, so the list is there again behind it.
          onSelect={handleSelect}
          onClose={dayParam.close}
        />
      )}
    </PageFrame>
  );
}
