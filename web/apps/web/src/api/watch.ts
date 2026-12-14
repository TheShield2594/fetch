/**
 * What has been watched, what is part-way through, and what is on next.
 */

import { request, validated } from "./client";
import { parseCalendarResponse, parseSeriesProgressListResponse, parseWatchHistoryResponse } from "@fetch/shared/contracts";
import type {
  CheckIn,
  DetailedWatchStats,
  PlaybackProgress,
  EpisodeInfo,
  RemovedEpisodePlay,
  RemovedSeasonPlay,
  ScrobbleSession,
  WatchEvent,
  WatchStats,
  WatchedEpisode,
  WatchPattern,
  YearInReviewStats,
} from "./types";

/** When a manual mark says the watch happened. */
export interface WatchTime {
  /** ISO 8601. */
  watchedAt: string;
  dateUnknown?: boolean | undefined;
}

export const watchApi = {
  async getSeriesProgress(signal?: AbortSignal) {
    const res = await request<unknown>("/series/progress", { signal });
    return validated("/series/progress", parseSeriesProgressListResponse, res).progress;
  },
  async getWatchHistory(
    limit = 10,
    offset = 0,
    opts?: {
      imdbId?: string | undefined;
      type?: "movie" | "episode" | undefined;
      /** Title text: films by name, episodes by their show's. */
      q?: string | undefined;
      /** A genre in the taxonomy Stats counts in: only titles of it (#1102). */
      genre?: string | undefined;
      /** ISO instant; only watches before it. Offsets then count from there. */
      before?: string | undefined;
      signal?: AbortSignal | undefined;
    }
  ) {
    const params = new URLSearchParams({ limit: String(limit), offset: String(offset) });
    if (opts?.imdbId) params.set("imdbId", opts.imdbId);
    if (opts?.type) params.set("type", opts.type);
    if (opts?.q) params.set("q", opts.q);
    if (opts?.genre) params.set("genre", opts.genre);
    if (opts?.before) params.set("before", opts.before);
    const res = await request<unknown>(`/watch/history?${params}`, { signal: opts?.signal });
    return validated("/watch/history", parseWatchHistoryResponse, res).history;
  },
  /**
   * Every title the profile has watched, however long ago: films by id, shows
   * by their series id. For filtering out what's been seen, which the newest
   * page of history can't do.
   */
  getWatchedTitles(signal?: AbortSignal) {
    return request<{ movies: string[]; series: string[] }>("/watch/titles", { signal });
  },
  /** The months that have history in them, newest first — for jumping to one. */
  async getWatchHistoryMonths(opts?: { type?: "movie" | "episode" | undefined; signal?: AbortSignal | undefined }) {
    const params = new URLSearchParams();
    // The reader's zone, so a month here is the same month the day headings are in.
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    if (tz) params.set("tz", tz);
    if (opts?.type) params.set("type", opts.type);
    const res = await request<{ months?: { month: string; events: number }[] }>(
      `/watch/history/months?${params}`,
      { signal: opts?.signal }
    );
    return Array.isArray(res.months) ? res.months : [];
  },
  getWatchStats(signal?: AbortSignal) {
    return request<WatchStats>("/watch/stats", { signal });
  },
  /**
   * Answers with the episode the server marked. An API from before it did
   * answers 204, which arrives as `undefined`.
   */
  async markNextEpisodeWatched(imdbId: string, when?: WatchTime) {
    const marked = await request<{ season?: unknown; episode?: unknown } | undefined>(
      `/series/${encodeURIComponent(imdbId)}/watch-next`,
      when ? { method: "POST", body: JSON.stringify(when) } : { method: "POST" }
    );
    // An answer without both numbers can't name the episode (or undo it):
    // the same "can't say" as an older API's empty 204, never "S undefined".
    return marked && typeof marked.season === "number" && typeof marked.episode === "number"
      ? { season: marked.season, episode: marked.episode }
      : undefined;
  },
  getDetailedStats(signal?: AbortSignal) {
    return request<DetailedWatchStats>("/watch/stats/detailed", { signal });
  },
  /** Plays by weekday and hour, cut in the reader's own time zone. */
  getWatchPattern(signal?: AbortSignal) {
    const params = new URLSearchParams();
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    if (tz) params.set("tz", tz);
    return request<WatchPattern>(`/watch/stats/pattern?${params}`, { signal });
  },
  getYearInReview(year: number) {
    return request<YearInReviewStats>(`/watch/stats/year/${year}`);
  },
  getSeasonEpisodes(imdbId: string, seasonNumber: number, signal?: AbortSignal) {
    return request<{ episodes: EpisodeInfo[] }>(
      `/meta/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/episodes`, { signal }
    );
  },
  getWatchedEpisodes(imdbId: string, signal?: AbortSignal) {
    return request<{ episodes: WatchedEpisode[] }>(
      `/series/${encodeURIComponent(imdbId)}/watched-episodes`, { signal }
    );
  },
  /** Without `when`, the watch is now. */
  markEpisodeWatched(imdbId: string, seasonNumber: number, episodeNumber: number, when?: WatchTime) {
    return request<void>(
      `/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/episode/${episodeNumber}/watch`,
      when ? { method: "POST", body: JSON.stringify(when) } : { method: "POST" }
    );
  },
  /**
   * Deletes every play of the episode, and answers with what it deleted so the
   * caller can offer to put it back. `removed` is absent from an older API,
   * which answered 204.
   */
  unmarkEpisodeWatched(imdbId: string, seasonNumber: number, episodeNumber: number) {
    return request<{ removed?: RemovedEpisodePlay[] | undefined } | undefined>(
      `/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/episode/${episodeNumber}/watch`,
      { method: "DELETE" }
    );
  },
  /**
   * Deletes every play of every episode of a season (#1309), answering with
   * what it deleted — each play naming its episode — so the caller can offer
   * to put them back. `removed` is empty when nothing of the season was watched.
   */
  unmarkSeasonWatched(imdbId: string, seasonNumber: number) {
    return request<{ removed: RemovedSeasonPlay[] }>(
      `/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/watched`,
      { method: "DELETE" }
    );
  },
  /**
   * `when` is the time every episode is logged at — now, without it — and
   * `watchedAtByEpisode` overrides it for the episodes it names (their air
   * dates, for "Release dates").
   */
  markSeasonWatched(
    imdbId: string,
    seasonNumber: number,
    episodeNumbers: number[],
    when?: WatchTime,
    watchedAtByEpisode?: Record<number, string>
  ) {
    // `markedEpisodes`: exactly the episodes this call added, for an Undo (#1307).
    // Absent from an API older than it.
    return request<{ marked: number; total: number; markedEpisodes?: number[] | undefined }>(
      `/series/${encodeURIComponent(imdbId)}/season/${seasonNumber}/watch-all`,
      { method: "POST", body: JSON.stringify({ episodeNumbers, ...when, ...(watchedAtByEpisode ? { watchedAtByEpisode } : {}) }) }
    );
  },
  dropShow(imdbId: string) {
    return request<{ dropped: boolean }>(`/show/${encodeURIComponent(imdbId)}/drop`, { method: "POST" });
  },
  undropShow(imdbId: string) {
    return request<{ dropped: boolean }>(`/show/${encodeURIComponent(imdbId)}/drop`, { method: "DELETE" });
  },
  /** Deletes every play of a film (#1112). */
  unmarkMovie(imdbId: string) {
    return request<void>(`/watch/movie/${encodeURIComponent(imdbId)}`, { method: "DELETE" });
  },
  deleteWatchEvent(eventId: string) {
    return request<void>(`/watch/${encodeURIComponent(eventId)}`, { method: "DELETE" });
  },

  /**
   * Removes many history rows in one request (#1132). `ids` is capped at 200
   * per call — the route's limit — and the page chunks anything larger.
   * `deleted` says how many rows this profile actually lost, which can be
   * fewer than `ids.length` when the list moved between picking and
   * pressing.
   */
  deleteWatchEvents(ids: string[]) {
    return request<{ deleted: number }>("/watch/delete", {
      method: "POST",
      body: JSON.stringify({ ids }),
    });
  },
  /**
   * Changes a watch that already exists: its note — the only way to change
   * one, since the note travels with the event at creation time — or (#1303)
   * its date, or whether its date is known. Only the fields given are sent and changed;
   * `dateUnknown: true` alone keeps the date as it is.
   */
  updateWatchEvent(eventId: string, changes: { note?: string | null; watchedAt?: string; dateUnknown?: boolean }) {
    return request<{ watchEvent: WatchEvent }>(`/watch/${encodeURIComponent(eventId)}`, {
      method: "PATCH",
      body: JSON.stringify(changes),
    });
  },
  logWatch(payload: { type: "movie" | "episode"; imdbId: string; seriesImdbId?: string | undefined; season?: number | undefined; episode?: number | undefined; watchedAt: string; dateUnknown?: boolean | undefined; note?: string | null | undefined; plays?: number | undefined }) {
    return request<{ watchEvent: { id: string } }>("/watch", { method: "POST", body: JSON.stringify(payload) });
  },
  // Check-in
  getCheckin(signal?: AbortSignal) {
    return request<{ checkin: CheckIn | null }>("/checkin", { signal });
  },
  startCheckin(payload: { type: "movie" | "episode"; imdbId: string; seriesImdbId?: string | undefined; name: string; poster?: string | undefined; season?: number | undefined; episode?: number | undefined; runtime?: number | null | undefined }) {
    return request<{ checkin: CheckIn }>("/checkin", {
      method: "POST",
      body: JSON.stringify(payload),
    });
  },
  /**
   * Ends the open check-in. With `startedAt`, only the check-in that started
   * then: one that has replaced it answers 409 (`checkin_changed`) and stays open.
   */
  endCheckin(logWatch = false, startedAt?: string) {
    const bound = startedAt ? `&startedAt=${encodeURIComponent(startedAt)}` : "";
    return request<void>(`/checkin?log=${logWatch}${bound}`, { method: "DELETE" });
  },
  // Now playing (live Plex/Jellyfin scrobble sessions)
  getNowPlaying(signal?: AbortSignal) {
    return request<{ sessions: ScrobbleSession[] }>("/scrobble/now-playing", { signal });
  },
  // Resume points — where playback stopped part-way through a title
  getPlayback(signal?: AbortSignal) {
    return request<{ playback: PlaybackProgress[] }>("/playback", { signal });
  },
  /**
   * One title's resume point, or `{ playback: null }`: a film by its id, an
   * episode by the series id with its season and number.
   */
  getPlaybackFor(imdbId: string, episode?: { season: number; episode: number } | undefined, signal?: AbortSignal) {
    const query = episode ? `?season=${episode.season}&episode=${episode.episode}` : "";
    return request<{ playback: PlaybackProgress | null }>(`/playback/${encodeURIComponent(imdbId)}${query}`, { signal });
  },
  // Puts one back — the Undo after removing it from Continue Watching.
  savePlayback(payload: {
    type: "movie" | "episode";
    imdbId: string;
    season?: number | null | undefined;
    episode?: number | null | undefined;
    progress: number;
    positionSeconds?: number | null | undefined;
    durationSeconds?: number | null | undefined;
  }) {
    // `null` when the title was watched within minutes: the save is the tail of that finish.
    return request<{ playback: PlaybackProgress | null }>("/playback", { method: "PUT", body: JSON.stringify(payload) });
  },
  deletePlayback(id: string) {
    return request<void>(`/playback/${encodeURIComponent(id)}`, { method: "DELETE" });
  },
  // Calendar
  /** `days` days from `start` (YYYY-MM-DD, today when omitted); the start may be in the past. */
  async getCalendar(days = 30, start?: string) {
    const query = start ? `?days=${days}&start=${encodeURIComponent(start)}` : `?days=${days}`;
    return validated("/calendar", parseCalendarResponse, await request<unknown>(`/calendar${query}`));
  },
};
