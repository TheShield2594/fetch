import type { FastifyBaseLogger } from "fastify";
import type { PrismaClient } from "@prisma/client";
import { SECRET_CONTEXT, decryptSecret, encryptSecret } from "./lib/secret-box.js";
import { fetchWithPolicy } from "./lib/http.js";

/**
 * Told when Trakt refuses a refresh token (spent, revoked) and when one is
 * exchanged again. Kept as a hook so this client stays free of the
 * notification code: `lib/trakt-client.ts` turns it into an admin alert.
 */
export type TraktRefreshListener = {
  rejected: (tokenRowId: string, logger: FastifyBaseLogger) => void;
  refreshed: (tokenRowId: string) => void;
};

let refreshListener: TraktRefreshListener | null = null;

export const setTraktRefreshListener = (listener: TraktRefreshListener | null): void => {
  refreshListener = listener;
};

type TraktTokenPair = { accessToken: string; refreshToken: string };

// One refresh at a time per connected account. Trakt's refresh tokens are
// single-use, so two requests that 401 together (an import fetching four
// lists at once) used to each spend the same token: the first got a new pair,
// the rest got invalid_grant, and the account was flagged for sign-in — with
// an admin alert — while its tokens were perfectly good. Keyed by the token
// row rather than held on the client, so two clients of one account share it.
const refreshesInFlight = new Map<string, Promise<TraktTokenPair>>();

const TRAKT_API_BASE = "https://api.trakt.tv";
/** Trakt's sign-in host: authorize, code exchange and token refresh all live here. */
export const TRAKT_AUTH_BASE = "https://auth.trakt.tv";
const MAX_PAGES = 100;
const DEFAULT_POLL_MAX_PAGES = 20;
// A backfill walks every play the account has ever recorded, so it needs a far
// higher ceiling than an incremental poll: an account with a decade of history
// blows past 20 pages (2000 plays) in its first year alone, and anything the
// cap cuts off is history that silently never arrives.
const MAX_BACKFILL_PAGES = 1000;
const DEFAULT_BACKFILL_MAX_PAGES = 500;
const REQUEST_TIMEOUT_MS = 10_000;

function parseMaxPages(raw: string | undefined, fallback: number, ceiling: number): number {
  const parsed = raw !== undefined ? Number.parseInt(raw, 10) : NaN;
  if (!Number.isInteger(parsed) || parsed < 1) return fallback;
  return Math.min(parsed, ceiling);
}

const POLL_MAX_PAGES = parseMaxPages(process.env.TRAKT_POLL_MAX_PAGES, DEFAULT_POLL_MAX_PAGES, MAX_PAGES);
const BACKFILL_MAX_PAGES = parseMaxPages(
  process.env.TRAKT_BACKFILL_MAX_PAGES,
  DEFAULT_BACKFILL_MAX_PAGES,
  MAX_BACKFILL_PAGES
);
/** The page cap a full history walk runs under, for recording how far a cut-short backfill got. */
export const TRAKT_BACKFILL_MAX_PAGES = BACKFILL_MAX_PAGES;
const DEFAULT_TOKEN_EXPIRY_MS = 90 * 24 * 60 * 60 * 1000; // 90 days

export function computeTokenExpiresAt(expiresIn: number | undefined): Date {
  return typeof expiresIn === "number" && Number.isFinite(expiresIn) && expiresIn > 0
    ? new Date(Date.now() + expiresIn * 1000)
    : new Date(Date.now() + DEFAULT_TOKEN_EXPIRY_MS);
}

type TraktIds = {
  imdb?: string | null;
  tmdb?: number | null;
};

type TraktMoviePayload = {
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
};

type TraktShowPayload = {
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktRatedMoviePayload = {
  rated_at?: string;
  rating?: number;
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktRatedShowPayload = {
  rated_at?: string;
  rating?: number;
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktRatedSeasonPayload = {
  rated_at?: string;
  rating?: number;
  season?: {
    number?: number;
    ids?: TraktIds;
  };
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktRatedEpisodePayload = {
  rated_at?: string;
  rating?: number;
  episode?: {
    season?: number;
    number?: number;
    title?: string;
    ids?: TraktIds;
  };
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktCollectedMoviePayload = {
  collected_at?: string;
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktCollectedShowPayload = {
  last_collected_at?: string;
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktPersonalListPayload = {
  ids?: { trakt?: number; slug?: string };
  name?: string;
  description?: string | null;
  item_count?: number;
};

export type TraktListItemPayload = {
  type?: string;
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

/**
 * One history walk's entries, and whether its page cap cut it short. Trakt
 * answers newest-first, so what a cut-short walk is missing is its oldest end.
 */
export type TraktHistoryPage<T> = { items: T[]; truncated: boolean };

/** The parts of `/sync/last_activities` the history poll reads. */
export type TraktLastActivities = {
  movies?: { watched_at?: string | null } | null;
  episodes?: { watched_at?: string | null } | null;
};

/** Total plays on the account (`/users/me/stats`), by kind. */
export type TraktPlayCounts = { movies: number | null; episodes: number | null };

/** A `/sync/history` add: plays with the time each was watched. */
export type TraktHistoryAddPayload = {
  movies?: { ids: TraktMediaIds; watched_at: string }[];
  shows?: {
    ids: TraktMediaIds;
    seasons: { number: number; episodes: { number: number; watched_at: string }[] }[];
  }[];
};

export type TraktEpisodeHistoryPayload = {
  id?: number;
  watched_at?: string;
  action?: string;
  episode?: {
    season?: number;
    number?: number;
    title?: string;
    ids?: TraktIds;
  };
  show?: {
    title?: string;
    ids?: TraktIds;
  };
};

export type TraktMovieHistoryPayload = {
  id?: number;
  watched_at?: string;
  action?: string;
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
};

type TraktWatchedMoviePayload = {
  plays?: number;
  last_watched_at?: string;
  movie?: {
    title?: string;
    ids?: TraktIds;
  };
};

type TraktWatchedShowPayload = {
  plays?: number;
  last_watched_at?: string;
  show?: {
    title?: string;
    ids?: TraktIds;
  };
  seasons?: Array<{
    number?: number;
    episodes?: Array<{
      number?: number;
      plays?: number;
      last_watched_at?: string;
    }>;
  }>;
};

type TraktTokenResponse = {
  access_token: string;
  refresh_token: string;
  expires_in?: number;
};

/** A title's ids as Trakt takes them: `{ imdb }` usually, `{ tmdb }` for a title known only to TMDB. */
export type TraktMediaIds = Record<string, string | number>;

export type TraktScrobblePayload =
  | { movie: { ids: TraktMediaIds }; progress: number }
  | { show: { ids: TraktMediaIds }; episode: { season: number; number: number }; progress: number };

export type TraktScrobbleResponse = {
  id?: number;
  action?: string;
  progress?: number;
};

/**
 * One paused title from `/sync/playback/{movies,episodes}`. `id` is the
 * playback entry's own id, the one `DELETE /sync/playback/{id}` takes.
 */
export type TraktPlaybackPayload = {
  id?: number;
  progress?: number;
  paused_at?: string;
  type?: "movie" | "episode";
  movie?: { title?: string; ids?: TraktIds };
  episode?: { season?: number; number?: number; title?: string; ids?: TraktIds };
  show?: { title?: string; ids?: TraktIds };
};

export type TraktWatchlistMutationPayload = {
  movies?: { ids: TraktMediaIds }[];
  shows?: { ids: TraktMediaIds }[];
};

/** One entry of `/calendars/my/shows`. Only what the calendar reads is typed. */
export type TraktCalendarShowPayload = {
  first_aired?: string | null;
  episode?: { season?: number | null; number?: number | null } | null;
  show?: { ids?: { imdb?: string | null } | null } | null;
};

/** The longest window `/calendars/my/shows` answers in one request. */
const TRAKT_CALENDAR_MAX_DAYS = 31;

export class TraktClient {
  private readonly clientId: string;
  private readonly prisma: PrismaClient;
  /** The TraktToken row these tokens live in: the owning account's id. */
  private readonly tokenRowId: string;
  private accessToken: string;
  private refreshToken: string;
  /** The sign-in these tokens came from: changes each time the account is connected again. */
  readonly connectedAt: Date | null;

  private constructor(options: {
    clientId: string;
    accessToken: string;
    refreshToken: string;
    prisma: PrismaClient;
    tokenRowId: string;
    connectedAt: Date | null;
  }) {
    this.clientId = options.clientId;
    this.accessToken = options.accessToken;
    this.refreshToken = options.refreshToken;
    this.prisma = options.prisma;
    this.tokenRowId = options.tokenRowId;
    this.connectedAt = options.connectedAt;
  }

  /** A client for the Trakt account connected by `tokenRowId` (see lib/integration-owner.ts). */
  static async create(prisma: PrismaClient, tokenRowId: string): Promise<TraktClient> {
    const clientId = process.env.TRAKT_CLIENT_ID;

    if (!clientId) {
      throw new Error("Trakt is not configured. Set TRAKT_CLIENT_ID.");
    }

    const persistedToken = await prisma.traktToken.findUnique({ where: { id: tokenRowId } });

    if (!persistedToken) {
      throw new Error(
        "Trakt tokens are missing. Complete the OAuth flow or seed a TraktToken row in the database."
      );
    }

    const accessToken = decryptSecret(SECRET_CONTEXT.traktAccessToken, persistedToken.accessToken);
    const refreshToken = decryptSecret(SECRET_CONTEXT.traktRefreshToken, persistedToken.refreshToken);
    if (accessToken === null || refreshToken === null) {
      throw new Error(
        "Stored Trakt tokens could not be decrypted — the encryption key (FETCH_SECRET_KEY or API_TOKEN) has changed since they were saved. Reconnect Trakt from Settings."
      );
    }

    return new TraktClient({
      clientId,
      accessToken,
      refreshToken,
      prisma,
      tokenRowId,
      connectedAt: persistedToken.connectedAt ?? null
    });
  }

  async fetchWatchlistMovies(logger: FastifyBaseLogger): Promise<TraktMoviePayload[]> {
    return this.fetchAllPages<TraktMoviePayload>("/sync/watchlist/movies", logger);
  }

  async fetchWatchlistShows(logger: FastifyBaseLogger): Promise<TraktShowPayload[]> {
    return this.fetchAllPages<TraktShowPayload>("/sync/watchlist/shows", logger);
  }

  async fetchWatchedMovies(logger: FastifyBaseLogger): Promise<TraktWatchedMoviePayload[]> {
    return this.fetchAllPages<TraktWatchedMoviePayload>("/sync/watched/movies", logger);
  }

  async fetchWatchedShows(logger: FastifyBaseLogger): Promise<TraktWatchedShowPayload[]> {
    return this.fetchAllPages<TraktWatchedShowPayload>("/sync/watched/shows", logger);
  }

  // Ratings and the collection are only ever fetched in full, as part of a
  // one-time import, so they take the backfill cap rather than the poll-sized
  // default — a library past 10,000 entries would otherwise be cut off with
  // nothing to resume from.
  async fetchRatedMovies(logger: FastifyBaseLogger): Promise<TraktRatedMoviePayload[]> {
    return this.fetchAllPages<TraktRatedMoviePayload>("/sync/ratings/movies", logger, undefined, BACKFILL_MAX_PAGES);
  }

  async fetchRatedShows(logger: FastifyBaseLogger): Promise<TraktRatedShowPayload[]> {
    return this.fetchAllPages<TraktRatedShowPayload>("/sync/ratings/shows", logger, undefined, BACKFILL_MAX_PAGES);
  }

  async fetchRatedSeasons(logger: FastifyBaseLogger): Promise<TraktRatedSeasonPayload[]> {
    return this.fetchAllPages<TraktRatedSeasonPayload>("/sync/ratings/seasons", logger, undefined, BACKFILL_MAX_PAGES);
  }

  async fetchRatedEpisodes(logger: FastifyBaseLogger): Promise<TraktRatedEpisodePayload[]> {
    return this.fetchAllPages<TraktRatedEpisodePayload>("/sync/ratings/episodes", logger, undefined, BACKFILL_MAX_PAGES);
  }

  async fetchCollectionMovies(logger: FastifyBaseLogger): Promise<TraktCollectedMoviePayload[]> {
    return this.fetchAllPages<TraktCollectedMoviePayload>("/sync/collection/movies", logger, undefined, BACKFILL_MAX_PAGES);
  }

  async fetchCollectionShows(logger: FastifyBaseLogger): Promise<TraktCollectedShowPayload[]> {
    return this.fetchAllPages<TraktCollectedShowPayload>("/sync/collection/shows", logger, undefined, BACKFILL_MAX_PAGES);
  }

  /**
   * Episodes of the user's shows airing from `startDate` (YYYY-MM-DD) for
   * `days` days, with the instant each one airs. TMDB knows only the day; this
   * is where the calendar's air times come from. Trakt caps `days` at 33, so
   * longer windows are walked in steps.
   */
  async fetchMyShowsCalendar(
    startDate: string,
    days: number,
    logger: FastifyBaseLogger
  ): Promise<TraktCalendarShowPayload[]> {
    const out: TraktCalendarShowPayload[] = [];
    const start = new Date(`${startDate}T00:00:00Z`);
    for (let offset = 0; offset < days; offset += TRAKT_CALENDAR_MAX_DAYS) {
      const from = new Date(start);
      from.setUTCDate(from.getUTCDate() + offset);
      const span = Math.min(TRAKT_CALENDAR_MAX_DAYS, days - offset);
      const path = `/calendars/my/shows/${from.toISOString().slice(0, 10)}/${span}`;
      const response = await this.request(path, {
        method: "GET",
        headers: {
          "trakt-api-version": "2",
          "trakt-api-key": this.clientId,
          Authorization: `Bearer ${this.accessToken}`
        },
        logger
      });
      try {
        out.push(...((await response.json()) as TraktCalendarShowPayload[]));
      } catch {
        throw new Error(`Trakt API returned non-JSON response for ${path} (status ${response.status})`);
      }
    }
    return out;
  }

  /**
   * The user's own lists. Unlike the /sync endpoints this one is not paginated
   * — asking for page 2 returns the same full array again — so it is fetched as
   * a single request rather than through fetchAllPages, which would read that
   * repeat as more data and import every list twice.
   */
  async fetchPersonalLists(logger: FastifyBaseLogger): Promise<TraktPersonalListPayload[]> {
    const response = await this.request("/users/me/lists", {
      method: "GET",
      headers: {
        "trakt-api-version": "2",
        "trakt-api-key": this.clientId,
        Authorization: `Bearer ${this.accessToken}`
      },
      logger
    });

    try {
      return (await response.json()) as TraktPersonalListPayload[];
    } catch {
      throw new Error(`Trakt API returned non-JSON response for /users/me/lists (status ${response.status})`);
    }
  }

  // Movies and shows only: a personal list can also hold people, seasons and
  // episodes, none of which a Fetch list can hold.
  // With `requireComplete`, a list longer than the page cap is an error rather
  // than its first pages: a linked list's sync reads anything missing as removed.
  async fetchPersonalListItems(
    listId: number,
    logger: FastifyBaseLogger,
    options: { requireComplete?: boolean } = {}
  ): Promise<TraktListItemPayload[]> {
    const path = `/users/me/lists/${listId}/items/movie,show`;
    const { items, truncated } = await this.fetchPages<TraktListItemPayload>(path, logger);
    if (truncated && options.requireComplete) {
      throw new Error(`Trakt list ${listId} is longer than ${MAX_PAGES} pages and can't be read in full`);
    }
    return items;
  }

  // Any list by its Trakt id — the TV's collection sources name lists this way,
  // public ones included, so `/users/me/lists` alone would not cover them. One
  // page is enough for a preview.
  async fetchListItemsPage(listId: number, mediaType: "movie" | "show", logger: FastifyBaseLogger): Promise<TraktListItemPayload[]> {
    const response = await this.request(`/lists/${listId}/items/${mediaType}?limit=20`, {
      method: "GET",
      headers: {
        "trakt-api-version": "2",
        "trakt-api-key": this.clientId,
        Authorization: `Bearer ${this.accessToken}`
      },
      logger
    });
    try {
      return (await response.json()) as TraktListItemPayload[];
    } catch {
      throw new Error(`Trakt API returned non-JSON response for /lists/${listId}/items (status ${response.status})`);
    }
  }

  // No `startAt` means "everything Trakt has", not "the recent window with no
  // lower bound": the request goes out without `start_at` and under the much
  // larger backfill page cap, so a first sync brings in years of history rather
  // than the tail an incremental poll is sized for.
  //
  // Either way the answer says whether the page cap cut the walk short, so the
  // poll never records a window as covered when its oldest end never arrived.
  async fetchMovieHistory(
    logger: FastifyBaseLogger,
    startAt?: string
  ): Promise<TraktHistoryPage<TraktMovieHistoryPayload>> {
    return this.fetchHistory<TraktMovieHistoryPayload>("/sync/history/movies", logger, startAt);
  }

  async fetchEpisodeHistory(
    logger: FastifyBaseLogger,
    startAt?: string
  ): Promise<TraktHistoryPage<TraktEpisodeHistoryPayload>> {
    return this.fetchHistory<TraktEpisodeHistoryPayload>("/sync/history/episodes", logger, startAt);
  }

  // An incremental poll is sized for the plays of a few minutes, but one
  // window can carry far more: a season marked watched in another app, or a
  // server that was down for a week. Trakt answers newest-first, so stopping
  // at the poll cap would drop the oldest plays of the window — and the
  // watermark would then step over them for good. Past the poll cap the walk
  // carries on, under the backfill cap, rather than stopping there.
  private async fetchHistory<T>(
    path: string,
    logger: FastifyBaseLogger,
    startAt: string | undefined
  ): Promise<TraktHistoryPage<T>> {
    if (!startAt) return this.fetchPages<T>(path, logger, undefined, BACKFILL_MAX_PAGES);
    const queryParams = { start_at: startAt };
    const recent = await this.fetchPages<T>(path, logger, queryParams, POLL_MAX_PAGES);
    if (!recent.truncated || BACKFILL_MAX_PAGES <= POLL_MAX_PAGES) return recent;
    logger.info({ path, pages: POLL_MAX_PAGES }, "Trakt history window is longer than a poll; reading the rest of it");
    const rest = await this.fetchPages<T>(path, logger, queryParams, BACKFILL_MAX_PAGES, POLL_MAX_PAGES + 1);
    return { items: [...recent.items, ...rest.items], truncated: rest.truncated };
  }

  /**
   * One stretch of history between two times, newest first, starting at
   * `firstPage` and reading at most `maxPages` pages (the backfill cap by
   * default). A poll uses it to carry on through a backlog an earlier, capped
   * walk stopped short of, and to look up one play by its time.
   */
  async fetchHistoryRange<K extends "movies" | "episodes">(
    kind: K,
    logger: FastifyBaseLogger,
    range: { startAt?: string | null | undefined; endAt?: string | null | undefined; firstPage?: number; maxPages?: number }
  ): Promise<TraktHistoryPage<K extends "movies" ? TraktMovieHistoryPayload : TraktEpisodeHistoryPayload>> {
    const queryParams: Record<string, string> = {};
    if (range.startAt) queryParams.start_at = range.startAt;
    if (range.endAt) queryParams.end_at = range.endAt;
    const firstPage = Math.max(1, range.firstPage ?? 1);
    const pages = Math.max(1, Math.min(range.maxPages ?? BACKFILL_MAX_PAGES, BACKFILL_MAX_PAGES));
    return this.fetchPages(`/sync/history/${kind}`, logger, queryParams, firstPage + pages - 1, firstPage);
  }

  /** When the account's history last changed, by kind: a backdated play moves these too. */
  async fetchLastActivities(logger: FastifyBaseLogger): Promise<TraktLastActivities> {
    const response = await this.request("/sync/last_activities", {
      method: "GET",
      headers: this.jsonHeaders(),
      logger
    });
    try {
      return (await response.json()) as TraktLastActivities;
    } catch {
      throw new Error(`Trakt API returned non-JSON response for /sync/last_activities (status ${response.status})`);
    }
  }

  /**
   * The account's total plays by kind, from `/users/me/stats`. What tells a
   * backdated add apart from a live play when both land between two polls.
   */
  async fetchPlayCounts(logger: FastifyBaseLogger): Promise<TraktPlayCounts> {
    const response = await this.request("/users/me/stats", {
      method: "GET",
      headers: this.jsonHeaders(),
      logger
    });
    let body: { movies?: { plays?: unknown } | null; episodes?: { plays?: unknown } | null };
    try {
      body = (await response.json()) as typeof body;
    } catch {
      throw new Error(`Trakt API returned non-JSON response for /users/me/stats (status ${response.status})`);
    }
    const plays = (value: unknown) => (typeof value === "number" && Number.isFinite(value) && value >= 0 ? value : null);
    return { movies: plays(body?.movies?.plays), episodes: plays(body?.episodes?.plays) };
  }

  /** Adds plays to history at the times given, unlike a scrobble, which Trakt dates to now. */
  async addToHistory(payload: TraktHistoryAddPayload, logger: FastifyBaseLogger): Promise<void> {
    await this.request("/sync/history", {
      method: "POST",
      headers: this.jsonHeaders(),
      body: JSON.stringify(payload),
      logger
    });
  }

  /** Removes plays from history by their history ids. */
  async removeFromHistory(historyIds: number[], logger: FastifyBaseLogger): Promise<void> {
    await this.request("/sync/history/remove", {
      method: "POST",
      headers: this.jsonHeaders(),
      body: JSON.stringify({ ids: historyIds }),
      logger
    });
  }

  // Every paused title Trakt holds, which is rarely more than a page or two.
  // The incremental poll's page cap is plenty and keeps a pathological account
  // from turning a resume-point refresh into a backfill.
  async fetchPlayback(type: "movies" | "episodes", logger: FastifyBaseLogger): Promise<TraktPlaybackPayload[]> {
    return this.fetchAllPages<TraktPlaybackPayload>(`/sync/playback/${type}`, logger, undefined, POLL_MAX_PAGES);
  }

  async removePlayback(id: number, logger: FastifyBaseLogger): Promise<void> {
    await this.request(`/sync/playback/${id}`, {
      method: "DELETE",
      headers: {
        "trakt-api-version": "2",
        "trakt-api-key": this.clientId,
        Authorization: `Bearer ${this.accessToken}`
      },
      logger
    });
  }

  async scrobbleStart(payload: TraktScrobblePayload, logger: FastifyBaseLogger): Promise<TraktScrobbleResponse> {
    return this.postScrobble("/scrobble/start", payload, logger);
  }

  async scrobblePause(payload: TraktScrobblePayload, logger: FastifyBaseLogger): Promise<TraktScrobbleResponse> {
    return this.postScrobble("/scrobble/pause", payload, logger);
  }

  async scrobbleStop(payload: TraktScrobblePayload, logger: FastifyBaseLogger): Promise<TraktScrobbleResponse> {
    return this.postScrobble("/scrobble/stop", payload, logger);
  }

  private async postScrobble(
    path: string,
    payload: TraktScrobblePayload,
    logger: FastifyBaseLogger
  ): Promise<TraktScrobbleResponse> {
    const response = await this.request(path, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "trakt-api-version": "2",
        "trakt-api-key": this.clientId,
        Authorization: `Bearer ${this.accessToken}`
      },
      body: JSON.stringify(payload),
      logger
    });

    try {
      return (await response.json()) as TraktScrobbleResponse;
    } catch (error) {
      logger.warn({ error, path }, "Failed to parse Trakt scrobble response as JSON");
      return {};
    }
  }

  async addToWatchlist(payload: TraktWatchlistMutationPayload, logger: FastifyBaseLogger): Promise<void> {
    await this.postWatchlistMutation("/sync/watchlist", payload, logger);
  }

  async removeFromWatchlist(payload: TraktWatchlistMutationPayload, logger: FastifyBaseLogger): Promise<void> {
    await this.postWatchlistMutation("/sync/watchlist/remove", payload, logger);
  }

  // A personal list's own CRUD, as the TV's TraktLibraryService does it. Used
  // for a Fetch list linked to a Trakt list (lib/list-links.ts). There is no
  // delete here on purpose: deleting a list on one side never deletes the other.
  async createPersonalList(name: string, logger: FastifyBaseLogger): Promise<TraktPersonalListPayload> {
    const response = await this.request("/users/me/lists", {
      method: "POST",
      headers: this.jsonHeaders(),
      body: JSON.stringify({ name, privacy: "private" }),
      logger
    });
    try {
      return (await response.json()) as TraktPersonalListPayload;
    } catch {
      throw new Error(`Trakt API returned non-JSON response for /users/me/lists (status ${response.status})`);
    }
  }

  async renamePersonalList(listId: number, name: string, logger: FastifyBaseLogger): Promise<void> {
    await this.request(`/users/me/lists/${listId}`, {
      method: "PUT",
      headers: this.jsonHeaders(),
      body: JSON.stringify({ name }),
      logger
    });
  }

  async addPersonalListItems(listId: number, payload: TraktWatchlistMutationPayload, logger: FastifyBaseLogger): Promise<void> {
    await this.postWatchlistMutation(`/users/me/lists/${listId}/items`, payload, logger);
  }

  async removePersonalListItems(listId: number, payload: TraktWatchlistMutationPayload, logger: FastifyBaseLogger): Promise<void> {
    await this.postWatchlistMutation(`/users/me/lists/${listId}/items/remove`, payload, logger);
  }

  private jsonHeaders(): Record<string, string> {
    return {
      "Content-Type": "application/json",
      "trakt-api-version": "2",
      "trakt-api-key": this.clientId,
      Authorization: `Bearer ${this.accessToken}`
    };
  }

  private async postWatchlistMutation(
    path: string,
    payload: TraktWatchlistMutationPayload,
    logger: FastifyBaseLogger
  ): Promise<void> {
    await this.request(path, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "trakt-api-version": "2",
        "trakt-api-key": this.clientId,
        Authorization: `Bearer ${this.accessToken}`
      },
      body: JSON.stringify(payload),
      logger
    });
  }

  private async fetchAllPages<T>(
    path: string,
    logger: FastifyBaseLogger,
    queryParams?: Record<string, string>,
    maxPages: number = MAX_PAGES
  ): Promise<T[]> {
    return (await this.fetchPages<T>(path, logger, queryParams, maxPages)).items;
  }

  // `firstPage` lets a walk carry on where an earlier, smaller-capped one
  // stopped; `maxPages` is the last page either way.
  private async fetchPages<T>(
    path: string,
    logger: FastifyBaseLogger,
    queryParams?: Record<string, string>,
    maxPages: number = MAX_PAGES,
    firstPage = 1
  ): Promise<TraktHistoryPage<T>> {
    const items: T[] = [];
    let page = firstPage;
    let hasMore = true;
    let reachedMaxPages = false;

    while (hasMore && page <= maxPages) {
      const response = await this.request(path, {
        method: "GET",
        headers: {
          "trakt-api-version": "2",
          "trakt-api-key": this.clientId,
          Authorization: `Bearer ${this.accessToken}`
        },
        queryParams,
        page,
        perPage: 100,
        logger
      });

      let pageItems: T[];
      try {
        pageItems = (await response.json()) as T[];
      } catch {
        throw new Error(`Trakt API returned non-JSON response for ${path} (page ${page}, status ${response.status})`);
      }
      items.push(...pageItems);

      const totalPagesHeader = response.headers.get("x-pagination-page-count");
      const totalPages = totalPagesHeader ? Number.parseInt(totalPagesHeader, 10) : NaN;

      if (!Number.isNaN(totalPages) && totalPages > 0) {
        hasMore = page < Math.min(totalPages, maxPages);
        reachedMaxPages = totalPages > maxPages && !hasMore;
      } else {
        hasMore = pageItems.length >= 100;
      }

      page += 1;

      if (hasMore && page > maxPages) {
        reachedMaxPages = true;
      }
    }

    if (reachedMaxPages) {
      logger.warn({ path, maxPages }, "Reached maximum Trakt pagination limit");
    }

    return { items, truncated: reachedMaxPages };
  }

  private async request(
    path: string,
    options: {
      method: "GET" | "POST" | "PUT" | "DELETE";
      headers: Record<string, string>;
      body?: string | undefined;
      queryParams?: Record<string, string> | undefined;
      page?: number | undefined;
      perPage?: number | undefined;
      logger: FastifyBaseLogger;
      allowRefresh?: boolean | undefined;
    }
  ): Promise<Response> {
    const url = new URL(path, TRAKT_API_BASE);
    if (options.page !== undefined) {
      url.searchParams.set("page", String(options.page));
    }

    if (options.queryParams) {
      for (const [key, value] of Object.entries(options.queryParams)) {
        url.searchParams.set(key, value);
      }
    }

    if (options.perPage !== undefined) {
      url.searchParams.set("limit", String(options.perPage));
    }

    // A full import walks hundreds of pages against an API that rate-limits at
    // 1,000 calls per five minutes, so a 429 mid-walk used to abort the import
    // partway through. The shared policy waits out what Trakt asks for and
    // retries reads only — a retried POST would double-count a scrobble or
    // re-add a collection item.
    const response = await fetchWithPolicy(
      url,
      {
        method: options.method,
        headers: { "User-Agent": "Fetch/1.0", ...options.headers },
        // A GET carries no body, and `RequestInit.body` spells that as a
        // missing key rather than an undefined value.
        ...(options.body !== undefined ? { body: options.body } : {}),
      },
      { timeoutMs: REQUEST_TIMEOUT_MS, concurrency: 4 }
    );

    if (response.status === 401 && options.allowRefresh !== false) {
      // Sent with a token that has since been replaced (another request
      // refreshed while this one was out): retry with the new one rather than
      // spending the refresh token again.
      if (options.headers.Authorization !== `Bearer ${this.accessToken}`) {
        return this.request(path, {
          ...options,
          headers: { ...options.headers, Authorization: `Bearer ${this.accessToken}` },
          allowRefresh: false
        });
      }
      await this.refreshAccessToken(options.logger);
      return this.request(path, {
        ...options,
        headers: {
          ...options.headers,
          Authorization: `Bearer ${this.accessToken}`
        },
        allowRefresh: false
      });
    }

    if (!response.ok) {
      const body = await response.text();
      throw new Error(`Trakt request failed (${response.status}) for ${path}: ${body}`);
    }

    return response;
  }

  private async refreshAccessToken(logger: FastifyBaseLogger): Promise<void> {
    // Keyed by the refresh token being spent, not the row alone: clients only
    // share a refresh of the same token, so a request started for a Trakt
    // account since replaced on this row can't join (and adopt) the new
    // account's refresh.
    const key = `${this.tokenRowId}\u0000${this.refreshToken}`;
    let inFlight = refreshesInFlight.get(key);
    if (!inFlight) {
      inFlight = this.exchangeRefreshToken(logger).finally(() => refreshesInFlight.delete(key));
      refreshesInFlight.set(key, inFlight);
    }
    const pair = await inFlight;
    this.accessToken = pair.accessToken;
    this.refreshToken = pair.refreshToken;
  }

  /** The stored pair, or null when the row is gone or can't be decrypted. */
  private async readStoredTokens(): Promise<TraktTokenPair | null> {
    const row = await this.prisma.traktToken.findUnique({ where: { id: this.tokenRowId } });
    if (!row) return null;
    const accessToken = decryptSecret(SECRET_CONTEXT.traktAccessToken, row.accessToken);
    const refreshToken = decryptSecret(SECRET_CONTEXT.traktRefreshToken, row.refreshToken);
    return accessToken !== null && refreshToken !== null ? { accessToken, refreshToken } : null;
  }

  private async exchangeRefreshToken(logger: FastifyBaseLogger): Promise<TraktTokenPair> {
    const spent = this.refreshToken;
    // No client secret: Trakt deprecated it for user sign-in. Refresh tokens
    // are single-use, so the pair in the response replaces the stored one.
    const response = await fetch(new URL("/oauth/token", TRAKT_AUTH_BASE), {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "User-Agent": "Fetch/1.0"
      },
      body: JSON.stringify({
        refresh_token: spent,
        client_id: this.clientId,
        grant_type: "refresh_token"
      }),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS)
    });

    if (!response.ok) {
      const body = await response.text();
      // A refresh token that is spent, revoked or from before Trakt's move to
      // auth.trakt.tv cannot be exchanged again; only signing in again helps.
      const rejected = body.includes("invalid_grant");
      if (rejected) {
        // Unless someone else spent it: another process (or a client built
        // before the last refresh) exchanged it and stored a new pair. Then the
        // account is fine and isn't flagged for sign-in, but this client fails
        // the request rather than adopt the stored pair: the row could equally
        // hold a different Trakt account connected since, and this client's
        // work (history ids, a sync cursor) belongs to the one it started with.
        // The next client built from the row starts clean. A failed lookup is
        // passed on as it is: not knowing is no reason to ask for a sign-in.
        const stored = await this.readStoredTokens();
        if (stored && stored.refreshToken !== spent) {
          logger.info("Trakt refresh token was already exchanged elsewhere; not flagging the account");
          throw new Error("Trakt tokens were replaced while this request was in flight; retry with a new client");
        }
        refreshListener?.rejected(this.tokenRowId, logger);
      }
      const hint = rejected ? " Reconnect Trakt from Settings." : "";
      throw new Error(`Failed to refresh Trakt token (${response.status}): ${body}${hint}`);
    }

    const tokenResponse = (await response.json()) as TraktTokenResponse;
    const pair: TraktTokenPair = {
      accessToken: tokenResponse.access_token,
      refreshToken: tokenResponse.refresh_token
    };

    const expiresAt = computeTokenExpiresAt(tokenResponse.expires_in);

    const accessToken = encryptSecret(SECRET_CONTEXT.traktAccessToken, pair.accessToken);
    const refreshToken = encryptSecret(SECRET_CONTEXT.traktRefreshToken, pair.refreshToken);

    // An update, not an upsert: if the account disconnected Trakt (or was
    // removed) while this refresh was in flight, the tokens stay gone. And only
    // while the row still holds the token just spent: if it now holds another
    // (a different Trakt account connected meanwhile), this pair belongs to
    // the old connection and must not overwrite it. The row is locked so the
    // check and the write see the same tokens.
    const persisted = await this.prisma.$transaction(async (tx) => {
      await tx.$executeRaw`SELECT id FROM "TraktToken" WHERE id = ${this.tokenRowId} FOR UPDATE`;
      const row = await tx.traktToken.findUnique({ where: { id: this.tokenRowId } });
      if (!row) return false;
      if (decryptSecret(SECRET_CONTEXT.traktRefreshToken, row.refreshToken) !== spent) return false;
      await tx.traktToken.update({ where: { id: this.tokenRowId }, data: { accessToken, refreshToken, expiresAt } });
      return true;
    });
    if (!persisted) {
      logger.info("Trakt connection changed during a token refresh; not storing or using the old account's pair");
      throw new Error("Trakt connection changed while this request was in flight; retry with a new client");
    }

    refreshListener?.refreshed(this.tokenRowId);
    logger.info("Trakt tokens refreshed and persisted");
    return pair;
  }
}
