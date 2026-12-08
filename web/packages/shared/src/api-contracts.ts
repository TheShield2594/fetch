// The api↔addon response contracts.
//
// The addon service is an HTTP client of the API, and every shape that crosses
// that boundary used to be retyped by hand on the addon side and asserted into
// existence with `response.json() as T`. A field the API renamed therefore
// surfaced as an empty Stremio row, days later, with nothing in the logs.
//
// So the shapes live here once, the API's own handlers are annotated with them
// (a rename fails `pnpm typecheck` rather than production), and the addon runs
// the matching parser at the boundary so a mismatch that does get through is a
// loud, named error instead of `undefined` propagating into a catalog.
//
// Parsers normalise: they return only the fields declared here, so nothing can
// come to depend on a field that was never validated. They validate what the
// addon actually reads and stay tolerant of everything else — this is a
// boundary check, not a schema for the whole API.

import type { StremioCatalogType } from "./catalogs.js";

export class ApiContractError extends Error {
  constructor(message: string, options?: ErrorOptions) {
    super(message, options);
    this.name = "ApiContractError";
  }
}

const fail = (detail: string): never => {
  throw new ApiContractError(detail);
};

const asObject = (value: unknown, what: string): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${what} must be an object`);
  }
  return value as Record<string, unknown>;
};

const asArray = (value: unknown, what: string): unknown[] =>
  Array.isArray(value) ? value : fail(`${what} must be an array`);

const asString = (value: unknown, what: string): string =>
  typeof value === "string" ? value : fail(`${what} must be a string`);

const optionalString = (value: unknown, what: string): string | undefined =>
  value === undefined || value === null ? undefined : asString(value, what);

const optionalNumber = (value: unknown, what: string): number | undefined => {
  if (value === undefined || value === null) return undefined;
  return typeof value === "number" && Number.isFinite(value) ? value : fail(`${what} must be a number`);
};

const nullableString = (value: unknown, what: string): string | null =>
  value === undefined || value === null ? null : asString(value, what);

const nullableNumber = (value: unknown, what: string): number | null => {
  if (value === undefined || value === null) return null;
  return typeof value === "number" && Number.isFinite(value) ? value : fail(`${what} must be a number`);
};

const optionalStringArray = (value: unknown, what: string): string[] | undefined => {
  if (value === undefined || value === null) return undefined;
  return asArray(value, what).map((entry, index) => asString(entry, `${what}[${index}]`));
};

const asCatalogType = (value: unknown, what: string): StremioCatalogType =>
  value === "movie" || value === "series" ? value : fail(`${what} must be "movie" or "series"`);

// ─── Catalog rows ───

/**
 * A catalog row as the API produces it. This is the API's own DTO, not the
 * Stremio wire shape — the addon adds `posterShape` and drops what Stremio has
 * no field for before answering a client.
 */
/*
 * Optional properties below are spelled `?: T | undefined` rather than `?: T`.
 *
 * The parsers normalise an absent or null field to `undefined` and set the key
 * anyway — `{ poster: undefined }`, not `{}` — because writing each field
 * conditionally would turn every parse into a chain of spreads for no gain to
 * any reader. Under `exactOptionalPropertyTypes` those are different types, so
 * the annotation says which one these actually are. The flag still bites where
 * it should: an option bag that tells "not set" from "set to undefined" (a
 * Prisma `where`, a `fetch` init) keeps its bare `?:`.
 */

export type FetchMetaPreview = {
  id: string;
  type: StremioCatalogType;
  name: string;
  poster?: string | undefined;
  year?: number | undefined;
  description?: string | undefined;
  genres?: string[] | undefined;
  rating?: number | undefined;
  /** The title's 16:9 backdrop, where the feed carries one (trending does). */
  background?: string | undefined;
};

export type MetasResponse = { metas: FetchMetaPreview[] };

export const parseMetasResponse = (value: unknown): MetasResponse => {
  const body = asObject(value, "response");
  const metas = asArray(body.metas, "metas").map((entry, index) => {
    const meta = asObject(entry, `metas[${index}]`);
    return {
      id: asString(meta.id, `metas[${index}].id`),
      type: asCatalogType(meta.type, `metas[${index}].type`),
      name: asString(meta.name, `metas[${index}].name`),
      poster: optionalString(meta.poster, `metas[${index}].poster`),
      year: optionalNumber(meta.year, `metas[${index}].year`),
      description: optionalString(meta.description, `metas[${index}].description`),
      genres: optionalStringArray(meta.genres, `metas[${index}].genres`),
      rating: optionalNumber(meta.rating, `metas[${index}].rating`),
      background: optionalString(meta.background, `metas[${index}].background`),
    };
  });
  return { metas };
};

// ─── Lists ───

/** `smart` (#1274): filled from saved TMDB Discover rules on the server, read-only to every client. */
export type FetchListKind = "watchlist" | "custom" | "collection" | "smart";

export type FetchList = {
  id: string;
  name: string;
  kind: FetchListKind;
};

/** `GET /lists`. `createdAt` is a Date on the wire-producing side. */
export type ListsResponse = {
  lists: (FetchList & { createdAt?: string | Date; itemCount?: number })[];
};

const asListKind = (value: unknown, what: string): FetchListKind =>
  value === "watchlist" || value === "custom" || value === "collection" || value === "smart"
    ? value
    : fail(`${what} must be one of: watchlist, custom, collection, smart`);

export const parseListsResponse = (value: unknown): { lists: FetchList[] } => {
  const body = asObject(value, "response");
  const lists = asArray(body.lists ?? [], "lists").map((entry, index) => {
    const list = asObject(entry, `lists[${index}]`);
    return {
      id: asString(list.id, `lists[${index}].id`),
      name: asString(list.name, `lists[${index}].name`),
      kind: asListKind(list.kind, `lists[${index}].kind`),
    };
  });
  return { lists };
};

// ─── Collaborative lists (#1016) ───
//
// Types only: the web app is the one client of these routes, and it is built
// from the same tree as the API.

/** What a profile a custom list is shared with may do: read it, or also add, remove and arrange its titles. */
export type ListMemberRole = "view" | "edit";

/** `GET /lists/:id/members`, `PUT /lists/:id/members/:profileId`: one profile a list is shared with. */
export type ListMember = {
  profileId: string;
  name: string;
  role: ListMemberRole;
  createdAt: string;
};

/** `GET /lists/:id/members`: who the list is shared with, and the other profiles in the account it could be. */
export type ListMembersResponse = {
  members: ListMember[];
  available: { profileId: string; name: string }[];
};

/** One entry of `GET /lists/shared`: a list another profile in the account shared with this one. */
export type SharedListSummary = {
  id: string;
  name: string;
  description: string | null;
  kind: "custom";
  sortMode: "manual" | "added" | "name" | "year" | "rating";
  ranked: boolean;
  createdAt: string;
  itemCount: number;
  /** Empty with `?fields=summary`. */
  covers: string[];
  coverUrl: string | null;
  backdropUrl: string | null;
  role: ListMemberRole;
  owner: { profileId: string; name: string };
};

export type SharedListsResponse = { lists: SharedListSummary[] };

export type FetchListItem = {
  imdbId: string;
  type: string;
  /** Title captured when the item was added — stands in until the metadata row lands. */
  title: string | null;
  metadata: {
    name: string;
    poster: string | null;
    year: number | null;
    genres?: string[] | undefined;
    rating?: number | null | undefined;
  } | null;
};

export type ListItemsResponse = {
  items: FetchListItem[];
  /** Opaque cursor for the next page; absent once the list is exhausted, and always absent when the caller asked for no `limit`. */
  nextCursor: string | null;
};

export const parseListItemsResponse = (value: unknown): ListItemsResponse => {
  const body = asObject(value, "response");
  const items = asArray(body.items ?? [], "items").map((entry, index) => {
    const item = asObject(entry, `items[${index}]`);
    const rawMetadata = item.metadata;
    const metadata =
      rawMetadata === undefined || rawMetadata === null
        ? null
        : (() => {
            const meta = asObject(rawMetadata, `items[${index}].metadata`);
            return {
              name: asString(meta.name, `items[${index}].metadata.name`),
              poster: nullableString(meta.poster, `items[${index}].metadata.poster`),
              year: nullableNumber(meta.year, `items[${index}].metadata.year`),
              genres: optionalStringArray(meta.genres, `items[${index}].metadata.genres`),
              rating: nullableNumber(meta.rating, `items[${index}].metadata.rating`),
            };
          })();
    return {
      imdbId: asString(item.imdbId, `items[${index}].imdbId`),
      type: asString(item.type, `items[${index}].type`),
      title: nullableString(item.title, `items[${index}].title`),
      metadata,
    };
  });
  return { items, nextCursor: nullableString(body.nextCursor, "nextCursor") };
};

// ─── Genres ───

export type GenresResponse = { genres: string[] };

export const parseGenresResponse = (value: unknown): GenresResponse => {
  const body = asObject(value, "response");
  return { genres: asArray(body.genres, "genres").map((g, i) => asString(g, `genres[${i}]`)) };
};

// ─── Profiles ───

export type ProfilesResponse = { profiles: { id: string; name?: string; hasPin?: boolean }[] };

export const parseProfilesResponse = (value: unknown): { profiles: { id: string }[] } => {
  const body = asObject(value, "response");
  const profiles = asArray(body.profiles ?? [], "profiles").map((entry, index) => ({
    id: asString(asObject(entry, `profiles[${index}]`).id, `profiles[${index}].id`),
  }));
  return { profiles };
};

// ─── Auth status ───

/**
 * `GET /auth/status` as `API_TOKEN` sees it. `multipleAccounts` is only sent to
 * that token; read as absent (false would claim something the API didn't say).
 */
export const parseAuthStatusResponse = (value: unknown): { multipleAccounts: boolean | null } => {
  const body = asObject(value, "response");
  return {
    multipleAccounts: body.multipleAccounts === undefined ? null : asBoolean(body.multipleAccounts, "multipleAccounts"),
  };
};

// ─── Addon config ───

export type AddonConfig = { enabledCatalogs: string[] };

/**
 * `GET /addon/config`. `aiConfigured` rides along because the addon needs it to
 * build a manifest and the alternative was a second round trip per manifest.
 */
export type AddonConfigResponse = {
  config: AddonConfig;
  availableCatalogs: { id: string; label: string; requiresAi: boolean }[];
  availableLists: { id: string; name: string }[];
  aiConfigured: boolean;
  stremioManifestPath: string | null;
  stremioManifestUrl: string | null;
  /** This profile's Stremio key, for the addon service's `/u/<profileId>/<key>/` URL. */
  stremioProfileKey: string | null;
};

export type AddonManifestConfig = { enabledCatalogs: string[]; aiConfigured: boolean };

export const parseAddonConfigResponse = (value: unknown): AddonManifestConfig => {
  const body = asObject(value, "response");
  const config = asObject(body.config, "config");
  return {
    enabledCatalogs: asArray(config.enabledCatalogs, "config.enabledCatalogs").map((c, i) =>
      asString(c, `config.enabledCatalogs[${i}]`)
    ),
    // Older API builds don't send this. Treating "absent" as false would hide
    // the AI catalogs a user explicitly enabled, so absent means "no opinion" —
    // the API's own filtering already dropped them if AI is unavailable.
    aiConfigured: typeof body.aiConfigured === "boolean" ? body.aiConfigured : true,
  };
};

/**
 * `POST /profiles/:id/addon-url/rotate`: the profile's new addon URLs. The old
 * ones stop working as soon as this answers.
 */
export type AddonUrlRotateResponse = {
  stremioManifestPath: string | null;
  stremioManifestUrl: string | null;
  stremioProfileKey: string | null;
};

/**
 * `GET /profiles/:id/addon-url/generation`, for the addon service only: which
 * generation of the profile's Stremio key is current, so the service can check
 * a signed `/u/<profileId>/<key>/` URL against it.
 */
export type StremioKeyGenerationResponse = { generation: number };

export const parseStremioKeyGenerationResponse = (value: unknown): StremioKeyGenerationResponse => {
  const body = asObject(value, "response");
  const generation = asNumber(body.generation, "generation");
  if (!Number.isInteger(generation) || generation < 0) throw new Error("generation must be a non-negative integer");
  return { generation };
};

// ─── RPDB ───

export type RpdbConfigResponse = { enabled: boolean; apiKey: string | null };

export const parseRpdbConfigResponse = (value: unknown): RpdbConfigResponse => {
  const body = asObject(value, "response");
  return {
    enabled: body.enabled === true,
    apiKey: nullableString(body.apiKey, "apiKey"),
  };
};

// ─── Preferences ───

export type PreferencesResponse = { spoilerProtection?: boolean };

export const parsePreferencesResponse = (value: unknown): PreferencesResponse => {
  const body = asObject(value, "response");
  return { spoilerProtection: body.spoilerProtection === true };
};

// ─── Series progress ───

export type SeriesProgressResponse = {
  progress?: {
    lastSeason: number;
    lastEpisode: number;
    totalEpisodes?: number | null;
    watchedEpisodes?: number | null;
  };
};

export const parseSeriesProgressResponse = (value: unknown): SeriesProgressResponse => {
  const body = asObject(value, "response");
  if (body.progress === undefined || body.progress === null) return {};
  const progress = asObject(body.progress, "progress");
  return {
    progress: {
      lastSeason: optionalNumber(progress.lastSeason, "progress.lastSeason") ?? 0,
      lastEpisode: optionalNumber(progress.lastEpisode, "progress.lastEpisode") ?? 0,
      totalEpisodes: nullableNumber(progress.totalEpisodes, "progress.totalEpisodes"),
      watchedEpisodes: nullableNumber(progress.watchedEpisodes, "progress.watchedEpisodes"),
    },
  };
};

// ─── Seasons and episodes ───

/** `GET /meta/series/:imdbId/seasons`. Seasons 1 and up: specials (season 0) are never among them (#1308). */
export type SeasonsResponse = {
  seasons: { seasonNumber: number; name: string; episodeCount: number; airYear: number | null; poster: string | null }[];
};

export const parseSeasonsResponse = (value: unknown): SeasonsResponse => {
  const body = asObject(value, "response");
  return {
    seasons: asArray(body.seasons, "seasons").map((entry, index) => {
      const season = asObject(entry, `seasons[${index}]`);
      return {
        seasonNumber: optionalNumber(season.seasonNumber, `seasons[${index}].seasonNumber`) ?? 0,
        name: optionalString(season.name, `seasons[${index}].name`) ?? "",
        episodeCount: optionalNumber(season.episodeCount, `seasons[${index}].episodeCount`) ?? 0,
        airYear: nullableNumber(season.airYear, `seasons[${index}].airYear`),
        poster: nullableString(season.poster, `seasons[${index}].poster`),
      };
    }),
  };
};

/** `GET /meta/series/:imdbId/season/:seasonNumber/episodes`. `airDate` is `YYYY-MM-DD`. */
export type EpisodesResponse = {
  episodes: { episodeNumber: number; name: string; airDate: string | null; still: string | null; runtime: number | null }[];
};

export const parseEpisodesResponse = (value: unknown): EpisodesResponse => {
  const body = asObject(value, "response");
  return {
    episodes: asArray(body.episodes, "episodes").map((entry, index) => {
      const episode = asObject(entry, `episodes[${index}]`);
      return {
        episodeNumber: optionalNumber(episode.episodeNumber, `episodes[${index}].episodeNumber`) ?? 0,
        name: optionalString(episode.name, `episodes[${index}].name`) ?? "",
        airDate: nullableString(episode.airDate, `episodes[${index}].airDate`),
        still: nullableString(episode.still, `episodes[${index}].still`),
        runtime: nullableNumber(episode.runtime, `episodes[${index}].runtime`),
      };
    }),
  };
};

// ─── The web client's boundary ───
//
// Everything above crosses api↔addon. What follows crosses api↔web, and it is
// there for a sharper reason: self-hosted upgrades are staggered *by design* —
// `FETCH_IMAGE_TAG` exists so a `web` image from one build can run against
// an `api` image from another — so version skew across this boundary is the
// expected case, not the exceptional one.
//
// `apps/web/src/api.ts` returns `response.json() as Promise<T>` for every one
// of its ~90 methods, which is an assertion the runtime never checks. For most
// of them a missing field renders as a blank, and that is survivable. For the
// three shapes below it is not: each is destructured or indexed without a
// guard on a hot path, so an older API answering `{ calendar: [...] }` without
// `airDate` reaches `entry.airDate.split("-")` and throws inside a `.map` —
// which the single global ErrorBoundary turns into a blank page for the whole
// app rather than a broken calendar.
//
// So these three are parsed at the boundary. A mismatch fails the one request
// that hit it, the section shows its own error state, and the rest of the app
// keeps working. The types are also what the API's own handlers are annotated
// with, so a rename fails `pnpm typecheck` rather than production.

/**
 * The array under `key`, defaulting to empty only when the key is *absent*.
 *
 * `body.history ?? []` looks equivalent and is not: it also swallows an
 * explicit `{ "history": null }`, which is a contract violation wearing an
 * empty state. The page would render "nothing watched yet" and be believed. An
 * omitted key is the honest case — a route that has nothing to send may leave
 * it out — so that one still defaults.
 */
const collection = (body: Record<string, unknown>, key: string): unknown =>
  key in body ? body[key] : [];

const asBoolean = (value: unknown, what: string): boolean =>
  typeof value === "boolean" ? value : fail(`${what} must be a boolean`);

const asNumber = (value: unknown, what: string): number =>
  typeof value === "number" && Number.isFinite(value) ? value : fail(`${what} must be a number`);

/**
 * `null` where the API sends one and `undefined` where it omits the key
 * entirely are the same absence to every caller, and the web's own types spell
 * that absence `?:`. Normalising to `undefined` keeps the two from having to be
 * told apart at every read site.
 */
const absentAsUndefined = <T>(value: unknown, read: () => T): T | undefined =>
  value === undefined || value === null ? undefined : read();

// ─── Calendar ───

/**
 * What a calendar entry is.
 *
 *   episode   the next episode of a series you are part-way through
 *   premiere  an episode 1 — a new season of a series you follow, or the first
 *             episode of one on your watchlist
 *   movie     a film on your watchlist, on its release date
 */
export type CalendarEntryKind = "episode" | "premiere" | "movie";

/** Which finale a calendar episode is; see `CalendarEntry.finale`. */
export type CalendarFinale = "season" | "series" | "mid_season";

/**
 * One dated thing on `GET /calendar`.
 *
 * Named for the episode it started as: `seriesImdbId` and `seriesName` are the
 * title's id and name, the film's own for a `movie`, and `season`, `episode`
 * and `episodeName` are null there because a film has none. `airDate` is the
 * day it airs or is released.
 *
 * `kind`, `still`, `backdrop`, `airsAt` and `watched` arrived later and are
 * optional on the wire; a response without them reads as an unwatched episode
 * with no artwork beyond the poster and no time of day. `finale` arrived later
 * still, and a response without it reads as no finale.
 */
export type CalendarEntry = {
  kind: CalendarEntryKind;
  seriesImdbId: string;
  seriesName: string;
  poster: string | null;
  /** The episode's own 16:9 still, where TMDB has one and spoiler protection allows it. */
  still: string | null;
  /** The title's 16:9 backdrop, the fallback for an entry with no still. */
  backdrop: string | null;
  season: number | null;
  episode: number | null;
  episodeName: string | null;
  airDate: string;
  /**
   * The instant it airs (ISO 8601), where a source knows it — Trakt, for a
   * profile that has connected it. TMDB knows only `airDate`, so null is the
   * usual case. Where set, it is what places the entry on a local day.
   */
  airsAt: string | null;
  /** Whether this profile has already watched it — the past half of a month. */
  watched: boolean;
  overview: string | null;
  /**
   * The finale this episode is, from TMDB's episode type: a season's, the
   * series' (a season finale of a show that has ended), or a mid-season one.
   * Null for any other episode and for films.
   */
  finale?: CalendarFinale | null;
};

export type CalendarResponse = { calendar: CalendarEntry[] };

/**
 * `airDate` is checked for shape *and* for being a day that exists: every
 * consumer splits it on "-" and feeds the three parts to `new Date(y, m - 1,
 * d)`, and that constructor rolls a nonsense day forward rather than refusing
 * it — "2026-02-30" silently becomes March 2nd, so the episode lands on the
 * wrong row of the calendar with nothing anywhere saying why. A string that is
 * a string but not a date at all is the same failure one step earlier: it
 * produces `Invalid Date`, which formats as the literal text "Invalid Date" on
 * the screen, days from the build that caused it.
 *
 * The round-trip is the check: `Date.UTC` normalises, so a date that survives
 * with its own three numbers intact is one that really exists.
 */
const asAirDate = (value: unknown, what: string): string => {
  const date = asString(value, what);
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
  if (!match) return fail(`${what} must be a YYYY-MM-DD date, got "${date}"`);
  const [year, month, day] = match.slice(1).map(Number) as [number, number, number];
  const utc = new Date(Date.UTC(year, month - 1, day));
  const real =
    utc.getUTCFullYear() === year && utc.getUTCMonth() === month - 1 && utc.getUTCDate() === day;
  return real ? date : fail(`${what} must be a day that exists, got "${date}"`);
};

/**
 * An ISO 8601 instant — a date, a time and an explicit offset — or null for an
 * absent one. `Date.parse` alone would take a bare "2026-09-15", which has no
 * time zone and lands on the 14th west of Greenwich; the date part must also
 * be a day that exists, for the reason `asAirDate` gives.
 */
const ISO_INSTANT = /^(\d{4}-\d{2}-\d{2})T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})$/;
const asInstantOrNull = (value: unknown, what: string): string | null => {
  if (value === undefined || value === null) return null;
  const text = asString(value, what);
  const match = ISO_INSTANT.exec(text);
  if (!match || Number.isNaN(Date.parse(text))) return fail(`${what} must be an ISO 8601 instant with an offset, got "${text}"`);
  asAirDate(match[1], what);
  return text;
};

const CALENDAR_KINDS: readonly CalendarEntryKind[] = ["episode", "premiere", "movie"];

/** Absent means an API from before kinds existed, which only ever sent episodes. */
const asCalendarKind = (value: unknown, what: string): CalendarEntryKind => {
  if (value === undefined || value === null) return "episode";
  return CALENDAR_KINDS.includes(value as CalendarEntryKind)
    ? (value as CalendarEntryKind)
    : fail(`${what} must be one of ${CALENDAR_KINDS.join(", ")}`);
};

const CALENDAR_FINALES: readonly CalendarFinale[] = ["season", "series", "mid_season"];

/** Absent means an API from before finales were marked: no finale. */
const asCalendarFinale = (value: unknown, what: string): CalendarFinale | null => {
  if (value === undefined || value === null) return null;
  return CALENDAR_FINALES.includes(value as CalendarFinale)
    ? (value as CalendarFinale)
    : fail(`${what} must be one of ${CALENDAR_FINALES.join(", ")}`);
};

export const parseCalendarResponse = (value: unknown): CalendarResponse => {
  const body = asObject(value, "response");
  const calendar = asArray(collection(body, "calendar"), "calendar").map((entry, index) => {
    const at = `calendar[${index}]`;
    const episode = asObject(entry, at);
    const kind = asCalendarKind(episode.kind, `${at}.kind`);
    // A film has no season or episode; anything else must say which one it is.
    const film = kind === "movie";
    return {
      kind,
      seriesImdbId: asString(episode.seriesImdbId, `${at}.seriesImdbId`),
      seriesName: asString(episode.seriesName, `${at}.seriesName`),
      poster: nullableString(episode.poster, `${at}.poster`),
      still: nullableString(episode.still ?? null, `${at}.still`),
      backdrop: nullableString(episode.backdrop ?? null, `${at}.backdrop`),
      season: film ? null : asNumber(episode.season, `${at}.season`),
      episode: film ? null : asNumber(episode.episode, `${at}.episode`),
      episodeName: film ? null : asString(episode.episodeName, `${at}.episodeName`),
      airDate: asAirDate(episode.airDate, `${at}.airDate`),
      airsAt: asInstantOrNull(episode.airsAt, `${at}.airsAt`),
      watched: episode.watched === undefined || episode.watched === null ? false : asBoolean(episode.watched, `${at}.watched`),
      overview: nullableString(episode.overview, `${at}.overview`),
      finale: asCalendarFinale(episode.finale, `${at}.finale`),
    };
  });
  return { calendar };
};

// ─── Series progress ───

/**
 * One in-progress series, as `GET /series/progress` returns it — the row behind
 * every Up Next card.
 *
 * The four season/episode numbers are required: `nextSeason`/`nextEpisode` are
 * what the "Continue · S2 E5" button marks watched, and a card that cannot say
 * which episode it means is worse than a card that is missing. Everything the
 * metadata row supplies can legitimately be absent — a series TMDB has nothing
 * for still has progress worth showing.
 */
export type SeriesProgress = {
  imdbId: string;
  name: string;
  poster?: string | undefined;
  background?: string | null | undefined;
  lastSeason: number;
  lastEpisode: number;
  nextSeason: number;
  nextEpisode: number;
  totalSeasons?: number | null | undefined;
  totalEpisodes?: number | null | undefined;
  watchedEpisodes?: number | null | undefined;
  /** Episodes in `lastSeason`, null when TMDB has no season data for the show. */
  seasonTotalEpisodes?: number | null | undefined;
  /** Episodes watched within `lastSeason`. */
  seasonWatchedEpisodes?: number | null | undefined;
  /** ISO 8601: the show's latest watch. Absent from an API older than the field. */
  lastWatchedAt?: string | null | undefined;
};

export type SeriesProgressListResponse = { progress: SeriesProgress[] };

export const parseSeriesProgressListResponse = (value: unknown): SeriesProgressListResponse => {
  const body = asObject(value, "response");
  const progress = asArray(collection(body, "progress"), "progress").map((entry, index) => {
    const at = `progress[${index}]`;
    const row = asObject(entry, at);
    return {
      imdbId: asString(row.imdbId, `${at}.imdbId`),
      name: asString(row.name, `${at}.name`),
      poster: optionalString(row.poster, `${at}.poster`),
      background: nullableString(row.background, `${at}.background`),
      lastSeason: asNumber(row.lastSeason, `${at}.lastSeason`),
      lastEpisode: asNumber(row.lastEpisode, `${at}.lastEpisode`),
      nextSeason: asNumber(row.nextSeason, `${at}.nextSeason`),
      nextEpisode: asNumber(row.nextEpisode, `${at}.nextEpisode`),
      totalSeasons: nullableNumber(row.totalSeasons, `${at}.totalSeasons`),
      totalEpisodes: nullableNumber(row.totalEpisodes, `${at}.totalEpisodes`),
      watchedEpisodes: nullableNumber(row.watchedEpisodes, `${at}.watchedEpisodes`),
      seasonTotalEpisodes: nullableNumber(row.seasonTotalEpisodes, `${at}.seasonTotalEpisodes`),
      seasonWatchedEpisodes: nullableNumber(row.seasonWatchedEpisodes, `${at}.seasonWatchedEpisodes`),
      lastWatchedAt: nullableString(row.lastWatchedAt, `${at}.lastWatchedAt`),
    };
  });
  return { progress };
};

// ─── Watch history ───

/**
 * One logged watch, as `GET /watch/history` returns it.
 *
 * `name` and `poster` come from the metadata row rather than from the event, so
 * both are absent for a title nothing has been fetched for yet — the history
 * page has always rendered around that (`event.name || "this watch"`), while
 * the type it was written against claimed `name: string`.
 */
export type WatchEvent = {
  id: string;
  imdbId: string;
  seriesImdbId?: string | undefined;
  type: "movie" | "episode";
  name: string | null;
  poster?: string | undefined;
  season?: number | undefined;
  episode?: number | undefined;
  /** ISO 8601. Meaningless when `dateUnknown` — the row still needs an order. */
  watchedAt: string;
  dateUnknown: boolean;
  /** Free text attached to this watch. Trakt imports carry theirs across. */
  note?: string | null | undefined;
  /**
   * Minutes — the film's length, or the show's usual episode length. Null when
   * the metadata has none, and when the API is older than the field.
   */
  runtime?: number | null | undefined;
  /** The profile's own rating (1–10) of this film or this episode. */
  rating?: number | null | undefined;
  /** For an episode: the profile's rating of the show it belongs to. */
  seriesRating?: number | null | undefined;
  /**
   * The profile watched this film, or this episode, before (#1306): an
   * earlier play exists, undated ones counting as earliest. Absent from an
   * API older than the field.
   */
  rewatch?: boolean | undefined;
};

export type WatchHistoryResponse = { history: WatchEvent[] };

const asWatchType = (value: unknown, what: string): "movie" | "episode" =>
  value === "movie" || value === "episode" ? value : fail(`${what} must be "movie" or "episode"`);

export const parseWatchHistoryResponse = (value: unknown): WatchHistoryResponse => {
  const body = asObject(value, "response");
  const history = asArray(collection(body, "history"), "history").map((entry, index) => {
    const at = `history[${index}]`;
    const event = asObject(entry, at);
    return {
      id: asString(event.id, `${at}.id`),
      imdbId: asString(event.imdbId, `${at}.imdbId`),
      seriesImdbId: optionalString(event.seriesImdbId, `${at}.seriesImdbId`),
      type: asWatchType(event.type, `${at}.type`),
      name: nullableString(event.name, `${at}.name`),
      poster: optionalString(event.poster, `${at}.poster`),
      season: absentAsUndefined(event.season, () => asNumber(event.season, `${at}.season`)),
      episode: absentAsUndefined(event.episode, () => asNumber(event.episode, `${at}.episode`)),
      watchedAt: asString(event.watchedAt, `${at}.watchedAt`),
      // An older API that doesn't send it never had the flag to set, and every
      // row it does send is a dated one.
      dateUnknown: event.dateUnknown === undefined ? false : asBoolean(event.dateUnknown, `${at}.dateUnknown`),
      note: nullableString(event.note, `${at}.note`),
      // Newer than the rest of the row. An API from before them sends none of
      // the three, which reads as "not known" rather than as a broken response.
      runtime: nullableNumber(event.runtime, `${at}.runtime`),
      rating: nullableNumber(event.rating, `${at}.rating`),
      seriesRating: nullableNumber(event.seriesRating, `${at}.seriesRating`),
      rewatch: event.rewatch === undefined ? undefined : asBoolean(event.rewatch, `${at}.rewatch`),
    };
  });
  return { history };
};
