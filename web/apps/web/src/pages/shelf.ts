import type { CheckIn, ListItemWithMeta, PlaybackProgress, SearchResult, SeriesProgress } from "../api";
import { cacheKeys } from "../utils/cacheKeys";

/*
 * The Shelf's data model: one row shape for everything the app tracks.
 *
 * Lists and History were separate destinations holding one idea — things you
 * are keeping track of — split by the storage they happened to land in. A show
 * in a list and a show in your history are the same kind of object to the
 * person looking at them, and the tabs were a filter wearing a costume.
 *
 * Unifying them is only an improvement if it costs no precision, which is the
 * whole reason this file exists rather than a `toCard()` in the page. A show is
 * counted in episodes, a film in one number and nothing else. Every builder
 * below produces the same `ShelfEntry`, but each one fills `meta` and `ruler`
 * in its own unit.
 *
 * Kept out of ShelfPage.tsx so the unit choices can be tested as facts rather
 * than asserted against rendered markup.
 */

/**
 * The Shelf's library — every title in every list — as it caches it
 * (ShelfPage). The ⌘K palette reads it too (#1208, utils/libraryMatches).
 */
export const SHELF_ITEMS_CACHE_KEY = cacheKeys.shelfItems;

/** Books are in the redesign but not in the schema, so there are two. */
export type ShelfKind = "show" | "film";

export type ShelfFilter = "all" | ShelfKind;

export const SHELF_FILTERS: readonly { value: ShelfFilter; label: string }[] = [
  { value: "all", label: "All" },
  { value: "show", label: "Shows" },
  { value: "film", label: "Films" },
] as const;

/** What `<ProgressRuler>` needs, or null where the kind has no total to measure. */
export type ShelfRuler = {
  value: number;
  total: number;
  partial?: number;
  discrete: boolean;
  label: string;
};

export type ShelfEntry = {
  /** Unique across kinds — a show and a film could otherwise collide on an id. */
  key: string;
  kind: ShelfKind;
  title: string;
  /** Poster or cover art. Null is normal; the Poster component draws initials. */
  art: string | null;
  /**
   * When this landed on the shelf, in epoch ms, for the default sort. `null`
   * for a row whose timestamp is unparseable, which sorts to the bottom rather
   * than to 1970.
   */
  addedAt: number | null;
  /** The metadata run that goes with the title — "Show · S3 E4 of 8", "Film · 2019". */
  meta: string;
  ruler: ShelfRuler | null;
  /** Release year where the source knows it, for the Library's year sort. */
  year: number | null;
  /** Ids of the lists this title is in. Empty for rows that come from a feed rather than a list. */
  lists: string[];
  /** Set on show and film rows, so the page can open the media detail panel. */
  item?: SearchResult;
  /** Set on Continue Watching rows: the resume point the card is drawn from. */
  playback?: PlaybackProgress;
};

const KIND_LABEL: Record<ShelfKind, string> = { show: "Show", film: "Film" };

/** Joined with the separator the whole redesign uses for metadata runs. */
export const metaLine = (...parts: (string | null | undefined | false)[]): string =>
  parts.filter((part): part is string => typeof part === "string" && part.length > 0).join(" · ");

/**
 * An entry's run without the kind that leads it — "2019" for "Film · 2019".
 * The Shelf's hero has the room to show the picture, which says the kind well
 * enough, and the run is the line under the title there. Rows that are part
 * way through a show carry no kind (the episode code says it), so only a
 * leading kind label goes, never the episode.
 */
export const metaWithoutKind = (entry: Pick<ShelfEntry, "meta">): string => {
  const [first, ...rest] = entry.meta.split(" · ");
  return first !== undefined && Object.values(KIND_LABEL).includes(first) ? rest.join(" · ") : entry.meta;
};

/**
 * A title from a feed, with what the library row for the same title already
 * knows filled in where the feed left it empty.
 *
 * The series-progress and playback feeds carry a name, a poster and little
 * else, so a show opened from Up next drew its panel with no year, genres or
 * overview until the detail bundle landed (#1106). The library has them, from
 * the list row's metadata. Only empty fields are filled: the feed's own values
 * (its backdrop, say) stay.
 */
export function withLibraryFacts(item: SearchResult, known: SearchResult | undefined): SearchResult {
  if (!known || known === item) return item;
  return {
    ...item,
    year: item.year ?? known.year,
    genres: item.genres.length > 0 ? item.genres : known.genres,
    description: item.description ?? known.description,
    rating: item.rating ?? known.rating,
    poster: item.poster ?? known.poster,
    background: item.background ?? known.background,
  };
}

/**
 * An ISO timestamp as epoch ms, or null when it is missing or unparseable.
 *
 * Null rather than `NaN`, because `NaN` compares false against everything and
 * would sort a broken row to wherever the comparator happened to leave it —
 * `buildShelf` files a null deliberately, at the end.
 */
export const parseTime = (value: string | null | undefined): number | null => {
  if (!value) return null;
  const ms = new Date(value).getTime();
  return Number.isNaN(ms) ? null : ms;
};

// Metadata rows are backfilled in the background, so an item can arrive with no
// metadata at all. The title captured when it was added stands in before the
// bare IMDb id, which is never what anyone is looking for. Same fallback chain
// the Lists page uses, so a row reads identically on both surfaces.
const listItemName = (item: ListItemWithMeta): string =>
  item.metadata?.name ?? item.title ?? item.imdbId;

/**
 * The `SearchResult` the media detail panel opens with. The panel refetches
 * everything it actually needs, so this only has to be accurate about identity
 * and good enough to paint the first frame.
 */
function listItemToSearchResult(item: ListItemWithMeta): SearchResult {
  return {
    imdbId: item.imdbId,
    type: item.type,
    name: listItemName(item),
    year: item.metadata?.year ?? null,
    poster: item.metadata?.poster ?? null,
    description: null,
    genres: item.metadata?.genres ?? [],
    rating: item.metadata?.rating ?? null,
    // Membership is what the Shelf is built out of, but which list a title is
    // in is not something the row shows — the panel refetches it on open.
    inWatchlist: false,
    lists: [],
  };
}

/**
 * A shelf row for a title in a list — a show or a film, depending on its type.
 *
 * This is the shape most of the grid is made of, and the one that knows the
 * least: a list row carries a title, a year and a poster, and nothing about how
 * far into it you are.
 */
export function shelfEntryFromListItem(item: ListItemWithMeta): ShelfEntry {
  const kind: ShelfKind = item.type === "series" ? "show" : "film";
  const year = item.metadata?.year;
  return {
    key: `${item.type}:${item.imdbId}`,
    kind,
    title: listItemName(item),
    art: item.metadata?.poster ?? null,
    addedAt: parseTime(item.addedAt),
    meta: metaLine(KIND_LABEL[kind], year ? String(year) : null),
    // A list row knows nothing about how far in you are — that lives in the
    // series progress feed, which the in-progress block above the grid reads.
    // Drawing an empty track here would say "not started" about a show you are
    // four episodes into.
    ruler: null,
    year: year ?? null,
    lists: [item.listId],
    item: listItemToSearchResult(item),
  };
}

/**
 * How far into the episode or film currently checked in, 0–1, or null.
 *
 * The check-in carries a start and an expiry stamped from the runtime, so the
 * elapsed fraction between them is the only partial-play signal the app has. It
 * is what part-fills the tick for the episode in flight, and what makes the
 * row's run say "42 min left".
 *
 * Read at call time rather than on a timer: the Shelf remounts on navigation
 * and refetches on focus, and a minute-by-minute re-render of the whole grid to
 * keep one number exact is a poor trade. It can therefore be a few minutes
 * stale on a tab left open, which is why it is only ever shown rounded.
 */
export function checkinProgress(checkin: CheckIn | null, now = Date.now()): number | null {
  if (!checkin?.expiresAt) return null;
  const start = parseTime(checkin.startedAt);
  const end = parseTime(checkin.expiresAt);
  if (start === null || end === null || end <= start) return null;
  return Math.min(Math.max((now - start) / (end - start), 0), 1);
}

/** Whole minutes left in the checked-in title, floored at zero, or null. */
export function checkinMinutesLeft(checkin: CheckIn | null, now = Date.now()): number | null {
  if (!checkin?.expiresAt) return null;
  const end = parseTime(checkin.expiresAt);
  if (end === null) return null;
  return Math.max(Math.round((end - now) / 60_000), 0);
}

/** The title a check-in is against: the series for an episode, the film itself. */
export const checkinTitleId = (checkin: CheckIn | null): string | null =>
  checkin ? (checkin.type === "episode" ? (checkin.seriesImdbId ?? checkin.imdbId) : checkin.imdbId) : null;

/**
 * An in-progress show row.
 *
 * The ruler measures the season the viewer is actually in whenever TMDB knows
 * how long it is, because that is the number next to the `S3 E4` in the same
 * row. Series-wide totals are the fallback and are labelled as such — a bar
 * called "season progress" filled from a series total is what made a show four
 * episodes into season one of three read as barely started.
 */
export function shelfEntryFromSeriesProgress(s: SeriesProgress, checkin: CheckIn | null, now = Date.now()): ShelfEntry {
  const isCheckedIn = checkinTitleId(checkin) === s.imdbId;
  const partial = isCheckedIn ? (checkinProgress(checkin, now) ?? 0) : 0;
  const minutesLeft = isCheckedIn ? checkinMinutesLeft(checkin, now) : null;

  /*
   * `seasonTotalEpisodes` and `seasonWatchedEpisodes` both describe
   * `lastSeason` — the season the last watch was in — and the API moves
   * `nextSeason` on once that season is finished. So the two only describe the
   * episode you are about to watch while both are the same season.
   *
   * Past that boundary they are a season you have completed and left: pairing
   * them with the next episode gives "S4 E1 of 8" where the 8 is season three's
   * length, under a ruler showing a full 8 of 8. The series-wide totals are
   * right there and actually answer the question, so they take over.
   */
  const seasonKnown =
    s.nextSeason === s.lastSeason &&
    typeof s.seasonWatchedEpisodes === "number" &&
    typeof s.seasonTotalEpisodes === "number" &&
    s.seasonTotalEpisodes > 0;
  const seriesKnown = typeof s.watchedEpisodes === "number" && !!s.totalEpisodes && s.totalEpisodes > 0;

  let ruler: ShelfRuler | null = null;
  if (seasonKnown) {
    ruler = {
      value: s.seasonWatchedEpisodes!,
      total: s.seasonTotalEpisodes!,
      partial,
      discrete: true,
      label: `Season ${s.lastSeason}: ${s.seasonWatchedEpisodes} of ${s.seasonTotalEpisodes} episodes watched`,
    };
  } else if (seriesKnown) {
    ruler = {
      value: s.watchedEpisodes!,
      total: s.totalEpisodes!,
      partial,
      discrete: true,
      label: `${s.watchedEpisodes} of ${s.totalEpisodes} episodes watched`,
    };
  }

  const episodeOfSeason = seasonKnown
    ? `S${s.nextSeason} E${s.nextEpisode} of ${s.seasonTotalEpisodes}`
    : `S${s.nextSeason} E${s.nextEpisode}`;

  return {
    key: `series:${s.imdbId}`,
    kind: "show",
    title: s.name,
    art: s.poster ?? null,
    // In-progress rows are ordered by how far along they are, not by when they
    // were added, so this is unused for them — and inventing a timestamp the
    // feed doesn't carry would be worse than admitting there isn't one.
    addedAt: null,
    // The time left joins the run only while an episode is checked in: the
    // ticks already say how many are watched, and saying it again in words
    // under them was a second caption nobody read.
    meta: metaLine(episodeOfSeason, minutesLeft !== null ? `${minutesLeft} min left` : null),
    ruler,
    year: null,
    lists: [],
    item: {
      imdbId: s.imdbId,
      type: "series",
      name: s.name,
      year: null,
      poster: s.poster ?? null,
      description: null,
      genres: [],
      rating: null,
      inWatchlist: false,
      lists: [],
      background: s.background ?? null,
    },
  };
}

/**
 * Whole minutes left in a paused title, or null when the player never said how
 * long it is.
 *
 * The reported position wins over the percentage when both are there: it is
 * what the player will actually seek to, and the percentage may have been
 * rounded by whichever client sent it. Floored at one, because "0 min left" on
 * a card that is still there reads as a fault rather than as nearly done.
 */
export function playbackMinutesLeft(p: PlaybackProgress): number | null {
  if (!p.durationSeconds || p.durationSeconds <= 0) return null;
  const position =
    typeof p.positionSeconds === "number" ? p.positionSeconds : (p.durationSeconds * p.progress) / 100;
  return Math.max(Math.round((p.durationSeconds - position) / 60), 1);
}

/**
 * A Continue Watching row — a film or an episode stopped part-way through.
 *
 * Measured within the one title rather than across the series: what a resume
 * point knows is how far into *this* episode you got, so the ruler is a
 * continuous bar of that, not the season's ticks. "42 min left" when the player
 * reported a runtime, the percentage when it only sent that.
 *
 * Keyed the way a list row or a series row is (`movie:` / `series:`), not by
 * the resume point's id. That is what lets the page count a paused film once
 * under Films and keep it out of the Library grid below, where it would
 * otherwise appear a second time.
 */
export function shelfEntryFromPlayback(p: PlaybackProgress): ShelfEntry {
  const isEpisode = p.type === "episode";
  const kind: ShelfKind = isEpisode ? "show" : "film";
  const title = p.name ?? p.imdbId;
  const percent = Math.round(p.progress);
  const minutesLeft = playbackMinutesLeft(p);
  const left = minutesLeft !== null ? `${minutesLeft} min left` : `${percent}% watched`;
  const episode = isEpisode && p.season != null && p.episode != null ? `S${p.season} E${p.episode}` : null;

  return {
    key: `${isEpisode ? "series" : "movie"}:${p.imdbId}`,
    kind,
    title,
    art: p.poster,
    addedAt: parseTime(p.pausedAt),
    // The episode code already says it is a show; only a film needs naming.
    meta: metaLine(isEpisode ? null : KIND_LABEL.film, episode, left),
    ruler: {
      value: p.progress,
      total: 100,
      discrete: false,
      label: episode ? `${title} ${episode}: ${left}` : `${title}: ${left}`,
    },
    year: null,
    lists: [],
    item: {
      imdbId: p.imdbId,
      type: isEpisode ? "series" : "movie",
      name: title,
      year: null,
      poster: p.poster,
      description: null,
      genres: [],
      rating: null,
      inWatchlist: false,
      lists: [],
      // The resume card is 16:9; without the backdrop it centre-cropped the
      // poster into that frame.
      background: p.background ?? null,
    },
    playback: p,
  };
}

/**
 * Whether a show's Up Next card is the same episode a resume point already
 * covers. It then belongs to Continue Watching alone — two cards for one
 * episode, one saying "start" and one saying "resume", is the duplicate a
 * viewer notices first.
 */
export const isResumedNextEpisode = (s: SeriesProgress, playback: PlaybackProgress[]): boolean =>
  playback.some(
    (p) => p.type === "episode" && p.imdbId === s.imdbId && p.season === s.nextSeason && p.episode === s.nextEpisode
  );

/**
 * The union, deduplicated and ordered.
 *
 * A title in three lists is one thing on a shelf, so the same `type:imdbId`
 * collapses to a single entry — the earliest-added one wins, because that is
 * when it actually arrived, whatever a later list says — carrying the ids of
 * every list it was found in. Rows with no usable
 * timestamp sort last rather than to the epoch, which would file every
 * metadata-less import above everything the user added deliberately.
 */
export function buildShelf(items: ListItemWithMeta[]): ShelfEntry[] {
  const byKey = new Map<string, ShelfEntry>();

  for (const item of items) {
    const entry = shelfEntryFromListItem(item);
    const existing = byKey.get(entry.key);
    if (!existing) {
      byKey.set(entry.key, entry);
      continue;
    }
    const lists = existing.lists.includes(item.listId) ? existing.lists : [...existing.lists, item.listId];
    if (existing.addedAt === null || (entry.addedAt !== null && entry.addedAt < existing.addedAt)) {
      byKey.set(entry.key, { ...entry, lists });
    } else {
      byKey.set(entry.key, { ...existing, lists });
    }
  }

  return [...byKey.values()].sort((a, b) => {
    if (a.addedAt === b.addedAt) return a.title.localeCompare(b.title);
    if (a.addedAt === null) return 1;
    if (b.addedAt === null) return -1;
    return b.addedAt - a.addedAt;
  });
}

/** How many entries each filter would show, for the counts on the filter row. */
export function countByKind(entries: ShelfEntry[]): Record<ShelfFilter, number> {
  const counts: Record<ShelfFilter, number> = { all: entries.length, show: 0, film: 0 };
  for (const entry of entries) counts[entry.kind] += 1;
  return counts;
}

/** Narrows to one kind. `all` is the identity, and returns the same array. */
export const applyShelfFilter = (entries: ShelfEntry[], filter: ShelfFilter): ShelfEntry[] =>
  filter === "all" ? entries : entries.filter((entry) => entry.kind === filter);

/* ─── The Library's sort ─────────────────────────────────── */

export type ShelfSort = "added" | "title" | "year" | "rating";

export const SHELF_SORTS: readonly { value: ShelfSort; label: string }[] = [
  { value: "added", label: "Recently added" },
  { value: "title", label: "Title" },
  { value: "year", label: "Year" },
  { value: "rating", label: "My rating" },
] as const;

/** The key a rating is looked up by: the same `type:imdbId` a list row's entry is keyed by. */
export const ratingKey = (type: string, imdbId: string) => `${type}:${imdbId}`;

/**
 * The library in the order asked for. `buildShelf` already returns it newest
 * first, so "added" is the identity. Everything else keeps title as the
 * tiebreak, and puts what it can't place — no year, no rating — at the end
 * rather than treating unknown as zero and filing it first or last by accident.
 */
export function sortShelf(entries: ShelfEntry[], sort: ShelfSort, ratings: ReadonlyMap<string, number> = new Map()): ShelfEntry[] {
  if (sort === "added") return entries;
  const byTitle = (a: ShelfEntry, b: ShelfEntry) => a.title.localeCompare(b.title);
  if (sort === "title") return [...entries].sort(byTitle);

  const value = (entry: ShelfEntry): number | null =>
    sort === "year" ? entry.year : (ratings.get(entry.key) ?? null);
  return [...entries].sort((a, b) => {
    const va = value(a);
    const vb = value(b);
    if (va === vb) return byTitle(a, b);
    if (va === null) return 1;
    if (vb === null) return -1;
    return vb - va;
  });
}

/* ─── Up next: tonight, and what is paused ──────────────── */

/** How many cards the Up next rail shows (the lead and the rail) before "See all". */
export const UP_NEXT_LIMIT = 12;

/** A show or film untouched this long is paused, not tonight's. */
export const PAUSED_AFTER_MS = 60 * 24 * 60 * 60 * 1000;

/**
 * Up next as tonight's rail.
 *
 * - One card per title: a show paused on one episode and moved on to the next
 *   is one show, so the most recently touched card for a key wins.
 * - Newest first, across resume points and series progress alike, so the lead
 *   is what was watched last whichever feed it came from.
 * - Anything untouched for `PAUSED_AFTER_MS` goes to `paused`: still there to
 *   pick up, but not crowding tonight. A card with no time at all (an API from
 *   before the field) stays in tonight's, where it always was.
 *
 * `shown` is tonight's first `UP_NEXT_LIMIT`, `more` the rest of tonight's.
 */
export function planUpNext<T extends { entry: { key: string }; touchedAt: number | null }>(
  items: readonly T[],
  now = Date.now(),
): { shown: T[]; more: T[]; paused: T[] } {
  const byKey = new Map<string, T>();
  for (const item of items) {
    const kept = byKey.get(item.entry.key);
    if (!kept || (item.touchedAt ?? -Infinity) > (kept.touchedAt ?? -Infinity)) byKey.set(item.entry.key, item);
  }
  // Stable for equal times, so the feeds' own order breaks ties.
  const ordered = [...byKey.values()].sort((a, b) => (b.touchedAt ?? -Infinity) - (a.touchedAt ?? -Infinity));
  const tonight = ordered.filter((item) => item.touchedAt === null || now - item.touchedAt <= PAUSED_AFTER_MS);
  const paused = ordered.filter((item) => item.touchedAt !== null && now - item.touchedAt > PAUSED_AFTER_MS);
  return { shown: tonight.slice(0, UP_NEXT_LIMIT), more: tonight.slice(UP_NEXT_LIMIT), paused };
}

/**
 * A title folded for a forgiving match: case and accents dropped, so
 * "amelie" finds "Amélie".
 */
export const foldForMatch = (text: string): string =>
  text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();
