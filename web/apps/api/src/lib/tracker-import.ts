import { ItemType, ListItemType, MetadataType, WatchEventType } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { watchEventDedupWhere } from "./watch-event-dedup.js";
import { upsertSeriesProgressIfNewer } from "./series-progress.js";
import { getDefaultWatchlist } from "./watchlist.js";
import { backfillMissingMetadata } from "./metadata.js";
import type { SeriesProgressCandidate } from "./types.js";
import { isUniqueConstraintError } from "./prisma-tolerant.js";
import type { TrackerImportSkips } from "./tracker-removals.js";

// What a tracker or media server sync brings into a profile: plays it knows
// about and titles on its watchlist. Shared by Simkl, MDBList, Plex, Jellyfin
// and Emby, so every one of them dedupes the same way.
//
// Plays are written directly rather than through `recordWatchEvent`, for the
// reason the Trakt import is: recording would push each one straight back out
// to every connected tracker, including the one it came from.

/**
 * `undated` marks a play the source knows happened but not when (a media
 * server item marked played by hand). It is dated to the sync, so it is only
 * added when the profile has no play of that title (or episode) at all —
 * otherwise every later sync, on a later day, would add it again.
 */
export type ImportedWatch =
  | { type: "movie"; imdbId: string; watchedAt: Date; title?: string | null | undefined; undated?: boolean }
  | {
      type: "episode";
      seriesImdbId: string;
      season: number;
      episode: number;
      watchedAt: Date;
      title?: string | null | undefined;
      undated?: boolean;
    };

export type ImportedWatchlistItem = { type: "movie" | "series"; imdbId: string; title?: string | null | undefined };

export type ImportSummary = { movies: number; episodes: number; watchlist: number; skipped: number };

const IMDB_ID = /^tt\d+$/;

const upsertItem = async (type: ItemType, imdbId: string, title: string | null | undefined) => {
  const name = title?.trim();
  await prisma.item.upsert({
    where: { type_imdbId: { type, imdbId } },
    create: { type, imdbId, ...(name ? { title: name } : {}) },
    update: name ? { title: name } : {},
  });
};

/**
 * Writes the plays and watchlist entries a sync found, skipping any the
 * profile already has: a play matches one on the same title (and episode) the
 * same UTC day, the rule every other import uses. Safe to run again over the
 * same items, which is what an incremental sync with an overlapping window does.
 *
 * [skips] leaves out what the website removed (lib/tracker-removals.ts), for
 * the services that would otherwise put it back.
 */
export const importTrackerItems = async (
  profileId: string,
  watches: ImportedWatch[],
  watchlist: ImportedWatchlistItem[],
  log?: FastifyBaseLogger,
  skips?: TrackerImportSkips
): Promise<ImportSummary> => {
  const summary: ImportSummary = { movies: 0, episodes: 0, watchlist: 0, skipped: 0 };
  const upserted = new Set<string>();
  const progress = new Map<string, SeriesProgressCandidate & { undated: boolean }>();
  const touched: { imdbId: string; type: MetadataType }[] = [];

  const ensureItem = async (type: ItemType, imdbId: string, title: string | null | undefined) => {
    const key = `${type}:${imdbId}`;
    if (upserted.has(key)) return;
    upserted.add(key);
    await upsertItem(type, imdbId, title);
    touched.push({ imdbId, type: type === ItemType.movie ? MetadataType.movie : MetadataType.series });
  };

  for (const watch of watches) {
    const imdbId = watch.type === "movie" ? watch.imdbId : watch.seriesImdbId;
    if (!IMDB_ID.test(imdbId) || Number.isNaN(watch.watchedAt.getTime()) || skips?.watch(watch)) {
      summary.skipped += 1;
      continue;
    }
    await ensureItem(watch.type === "movie" ? ItemType.movie : ItemType.series, imdbId, watch.title);

    const where = watch.undated
      ? watch.type === "movie"
        ? { profileId, type: WatchEventType.movie, imdbId }
        : { profileId, type: WatchEventType.episode, seriesImdbId: imdbId, season: watch.season, episode: watch.episode }
      : watch.type === "movie"
        ? watchEventDedupWhere({ profileId, type: WatchEventType.movie, imdbId, watchedAt: watch.watchedAt })
        : watchEventDedupWhere({
            profileId,
            type: WatchEventType.episode,
            imdbId,
            season: watch.season,
            episode: watch.episode,
            watchedAt: watch.watchedAt,
          });
    const existing = await prisma.watchEvent.findFirst({ where, select: { id: true, dateUnknown: true } });
    if (existing) {
      // A dated play landing on a row that was only "watched, date unknown"
      // gives that row its date, rather than being dropped as already there.
      if (existing.dateUnknown && !watch.undated) {
        await prisma.watchEvent.updateMany({
          where: { id: existing.id, dateUnknown: true },
          data: { watchedAt: watch.watchedAt, dateUnknown: false },
        });
      }
      continue;
    }

    // Flagged, so it reads as "watched, date unknown" rather than as a watch on
    // the day of the sync — in history, in this week's stats, and to the
    // duplicate finder, which pairs it with the dated play when one arrives.
    const dateUnknown = watch.undated === true;

    try {
      await prisma.watchEvent.create({
        data:
          watch.type === "movie"
            ? { type: WatchEventType.movie, imdbId, watchedAt: watch.watchedAt, dateUnknown, plays: 1, profileId }
            : {
                type: WatchEventType.episode,
                imdbId,
                seriesImdbId: imdbId,
                season: watch.season,
                episode: watch.episode,
                watchedAt: watch.watchedAt,
                dateUnknown,
                plays: 1,
                profileId,
              },
      });
    } catch (error) {
      // Another writer landed the same play first; it exists, which is all this wanted.
      if (isUniqueConstraintError(error)) continue;
      throw error;
    }

    if (watch.type === "movie") {
      summary.movies += 1;
    } else {
      summary.episodes += 1;
      const current = progress.get(imdbId);
      const undated = watch.undated === true;
      // An undated play carries the import's own time, which says nothing about
      // order: it never outranks a dated play, and a dated one always beats it.
      const later =
        !current ||
        (current.undated && !undated) ||
        (current.undated === undated && watch.watchedAt > current.lastWatchedAt) ||
        (watch.watchedAt.getTime() === current.lastWatchedAt.getTime() &&
          (watch.season > current.lastSeason ||
            (watch.season === current.lastSeason && watch.episode > current.lastEpisode)));
      if (later) {
        progress.set(imdbId, {
          lastSeason: watch.season,
          lastEpisode: watch.episode,
          lastWatchedAt: watch.watchedAt,
          undated,
        });
      }
    }
  }

  for (const [seriesImdbId, { undated, ...candidate }] of progress) {
    // Only undated plays of this show: they seed its progress when it has
    // none, but never move progress a dated play already set.
    if (undated) {
      const existing = await prisma.seriesProgress.findUnique({
        where: { profileId_seriesImdbId: { profileId, seriesImdbId } },
        select: { seriesImdbId: true },
      });
      if (existing) continue;
    }
    await upsertSeriesProgressIfNewer(profileId, seriesImdbId, candidate);
  }

  if (watchlist.length > 0) {
    const list = await getDefaultWatchlist(profileId);
    for (const item of watchlist) {
      if (!IMDB_ID.test(item.imdbId) || skips?.watchlist(item)) {
        summary.skipped += 1;
        continue;
      }
      await ensureItem(item.type === "movie" ? ItemType.movie : ItemType.series, item.imdbId, item.title);
      try {
        await prisma.listItem.create({
          data: { listId: list.id, type: item.type as ListItemType, imdbId: item.imdbId },
        });
        summary.watchlist += 1;
      } catch (error) {
        if (!isUniqueConstraintError(error)) throw error;
      }
    }
  }

  // Titles that only arrived by id get their posters and names in the background.
  backfillMissingMetadata(touched, log);
  return summary;
};
