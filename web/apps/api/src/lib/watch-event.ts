import { Prisma } from "@prisma/client";
import { prisma } from "./prisma.js";
import { isUniqueConstraintError } from "./prisma-tolerant.js";
import { upsertSeriesProgressIfNewer } from "./series-progress.js";
import { shouldRefreshAiRecsForProfile, getAiRecommendations } from "./ai.js";
import { aiRecsCacheDeleteForProfiles } from "./cache.js";
import { queueBackdatedTraktAdd, syncWatchEventToTrakt } from "./trakt-client.js";
import { pushWatchedToTrackers } from "./trackers.js";
import { watchEventDayWindow } from "./watch-event-dedup.js";
import { clearPlaybackProgress } from "./playback.js";
import { removeWatchedFromWatchlist } from "./watchlist-watched.js";
import type { RecordWatchParams } from "./types.js";

/**
 * Re-runs a read-then-write once if the dedup key rejected the write.
 *
 * The lookup below can only see rows that were committed when it ran, so two
 * writers recording the same play both used to reach the create and both used to
 * succeed. Now the loser gets P2002, and re-running takes the increment branch
 * against the row the winner wrote — which is what the caller wanted in the first
 * place. Once rather than in a loop: a second P2002 means the conflict is not the
 * one this exists to absorb, and swallowing it would hide a real fault.
 *
 * The same goes for the row disappearing between the read and the increment
 * (P2025): a duplicate merge (lib/watch-duplicates.ts) removing it while this
 * waited on its lock. Re-running finds the row that merge kept when it is on the
 * same day, or records the play as a row of its own, so the play is not lost.
 */
const isRecordNotFoundError = (error: unknown): boolean =>
  error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2025";

const withDedupRetry = async <T>(run: () => Promise<T>): Promise<T> => {
  try {
    return await run();
  } catch (error) {
    if (!isUniqueConstraintError(error) && !isRecordNotFoundError(error)) throw error;
    return await run();
  }
};

export const recordWatchEvent = async (params: RecordWatchParams) => {
  const { type, imdbId, seriesImdbId, season, episode, watchedAt, dateUnknown, note, source, profileId, log } = params;
  // More than one only when a removed row is being put back with its count.
  const playCount = params.plays ?? 1;
  // Left off a row of one, which is the column's default.
  const extraPlays = playCount > 1 ? { plays: playCount } : {};
  // A client's key for one manual write (#1532); absent when the caller had none.
  const clientWriteId = params.clientWriteId ?? undefined;
  // What a transaction below answers: the row, whether it was new, and whether
  // this call only found a write already recorded under this client's id.
  type TxOutcome = { watchEvent: Prisma.WatchEventGetPayload<object>; wasCreated: boolean; traktQueued: boolean; duplicate: boolean };

  const { gte: dayStart, lte: dayEnd } = watchEventDayWindow(watchedAt);

  if (type === "episode") {
    const resolvedSeriesImdbId = seriesImdbId ?? imdbId;
    const traktParams = {
      type: "episode" as const,
      imdbId: resolvedSeriesImdbId,
      seriesImdbId: resolvedSeriesImdbId,
      season,
      episode,
      profileId,
    };

    const { watchEvent, wasCreated, traktQueued, duplicate } = await withDedupRetry<TxOutcome>(() =>
      prisma.$transaction(async (tx: Prisma.TransactionClient) => {
        // A retry of a manual write whose first attempt may have been recorded
        // after all, its answer lost (#1532). The route answers these before
        // reaching here; this catches the race the unique index settles, when
        // the route's lookup missed a concurrent attempt that then won.
        if (clientWriteId !== undefined) {
          const seen = await tx.watchEvent.findFirst({ where: { profileId, clientWriteId } });
          if (seen) return { watchEvent: seen, wasCreated: false, traktQueued: false, duplicate: true };
        }

        const existing = await tx.watchEvent.findFirst({
          where: {
            profileId,
            type: "episode",
            seriesImdbId: resolvedSeriesImdbId,
            season: season ?? null,
            episode: episode ?? null,
            watchedAt: { gte: dayStart, lte: dayEnd },
          },
        });

        if (existing) {
          const updated = await tx.watchEvent.update({
            where: { id: existing.id },
            data: {
              plays: { increment: playCount },
              watchedAt,
              dateUnknown: dateUnknown ?? false,
              ...(note !== undefined ? { note } : {}),
              ...(clientWriteId !== undefined ? { clientWriteId } : {}),
            },
          });
          log.info(
            { imdbId: resolvedSeriesImdbId, season, episode, plays: updated.plays },
            `${source} scrobble: episode play incremented`
          );
          return { watchEvent: updated, wasCreated: false, traktQueued: await queueBackdatedTraktAdd(tx, updated, traktParams), duplicate: false };
        }

        const created = await tx.watchEvent.create({
          data: {
            type: "episode",
            imdbId: resolvedSeriesImdbId,
            seriesImdbId: resolvedSeriesImdbId,
            season: season ?? null,
            episode: episode ?? null,
            watchedAt,
            dateUnknown: dateUnknown ?? false,
            note: note ?? null,
            ...extraPlays,
            ...(clientWriteId !== undefined ? { clientWriteId } : {}),
            profileId,
          },
        });
        log.info({ imdbId: resolvedSeriesImdbId, season, episode }, `${source} scrobble: episode recorded`);
        return { watchEvent: created, wasCreated: true, traktQueued: await queueBackdatedTraktAdd(tx, created, traktParams), duplicate: false };
      })
    );

    // A write this client already made (#1532): answered, not counted again,
    // and without redoing the side effects its first attempt already did.
    if (duplicate) return { status: "recorded" as const, watchEvent, wasCreated };

    await clearPlaybackProgress(
      profileId,
      { type: "episode", imdbId: resolvedSeriesImdbId, season, episode },
      watchedAt,
      log
    );

    if (season != null && episode != null) {
      await upsertSeriesProgressIfNewer(profileId, resolvedSeriesImdbId, {
        lastSeason: season,
        lastEpisode: episode,
        lastWatchedAt: watchedAt,
      });
    }

    void removeWatchedFromWatchlist(profileId, [{ type: "series", imdbId: resolvedSeriesImdbId }], log);

    syncWatchEventToTrakt(watchEvent, traktParams, log, traktQueued);
    // Only a newly recorded play: a same-day repeat Simkl already has.
    if (wasCreated) {
      void pushWatchedToTrackers(profileId, { type: "episode", seriesImdbId: resolvedSeriesImdbId, season, episode, watchedAt }, log);
    }

    void (async () => {
      try {
        if (await shouldRefreshAiRecsForProfile(profileId)) {
          aiRecsCacheDeleteForProfiles([profileId]);
          await Promise.allSettled([
            getAiRecommendations("movie", 15, profileId, log),
            getAiRecommendations("series", 15, profileId, log),
          ]);
        }
      } catch (error) {
        log.warn(error, "Background AI recs refresh failed");
      }
    })();

    return { status: "recorded" as const, watchEvent, wasCreated };
  }

  const traktParams = { type: "movie" as const, imdbId, profileId };
  const { watchEvent, wasCreated, traktQueued, duplicate } = await withDedupRetry<TxOutcome>(() =>
    prisma.$transaction(async (tx: Prisma.TransactionClient) => {
      // As the episode branch above (#1532): the race the route's lookup lost.
      if (clientWriteId !== undefined) {
        const seen = await tx.watchEvent.findFirst({ where: { profileId, clientWriteId } });
        if (seen) return { watchEvent: seen, wasCreated: false, traktQueued: false, duplicate: true };
      }

      const existing = await tx.watchEvent.findFirst({
        where: { profileId, imdbId, type: "movie", watchedAt: { gte: dayStart, lte: dayEnd } },
      });

      if (existing) {
        const updated = await tx.watchEvent.update({
          where: { id: existing.id },
          data: {
            plays: { increment: playCount },
            watchedAt,
            dateUnknown: dateUnknown ?? false,
            ...(note !== undefined ? { note } : {}),
            ...(clientWriteId !== undefined ? { clientWriteId } : {}),
          },
        });
        log.info({ imdbId, plays: updated.plays }, `${source} scrobble: movie play incremented`);
        return { watchEvent: updated, wasCreated: false, traktQueued: await queueBackdatedTraktAdd(tx, updated, traktParams), duplicate: false };
      }

      const created = await tx.watchEvent.create({
        data: {
          type: "movie",
          imdbId,
          watchedAt,
          dateUnknown: dateUnknown ?? false,
          note: note ?? null,
          ...extraPlays,
          ...(clientWriteId !== undefined ? { clientWriteId } : {}),
          profileId,
        },
      });
      log.info({ imdbId }, `${source} scrobble: movie recorded`);
      return { watchEvent: created, wasCreated: true, traktQueued: await queueBackdatedTraktAdd(tx, created, traktParams), duplicate: false };
    })
  );

  // A write this client already made (#1532): answered, not counted again.
  if (duplicate) return { status: "recorded" as const, watchEvent, wasCreated };

  await clearPlaybackProgress(profileId, { type: "movie", imdbId }, watchedAt, log);

  void removeWatchedFromWatchlist(profileId, [{ type: "movie", imdbId }], log);

  syncWatchEventToTrakt(watchEvent, traktParams, log, traktQueued);
  if (wasCreated) void pushWatchedToTrackers(profileId, { type: "movie", imdbId, watchedAt }, log);

  void (async () => {
    try {
      if (await shouldRefreshAiRecsForProfile(profileId)) {
        aiRecsCacheDeleteForProfiles([profileId]);
        await Promise.allSettled([
          getAiRecommendations("movie", 15, profileId, log),
          getAiRecommendations("series", 15, profileId, log),
        ]);
      }
    } catch (error) {
      log.warn(error, "Background AI recs refresh failed");
    }
  })();

  return { status: "recorded" as const, watchEvent, wasCreated };
};
