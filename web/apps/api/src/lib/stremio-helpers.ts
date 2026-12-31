import { ItemType, ListItemType, ListSortMode } from "@prisma/client";
import { listItemOrderBy, orderedListItemKeys } from "./list-sort.js";
import { prisma } from "./prisma.js";
import { getRpdbApiKey, withRpdbPoster } from "./rpdb.js";
import { getDefaultWatchlist } from "./watchlist.js";
import { getDroppedSeriesIds } from "./dropped-shows.js";
import { backfillMissingMetadata } from "./metadata.js";
import type { ContinueMetaPreview, StremioMetaPreview, StremioMetaType } from "./types.js";

export const buildMetasFromIds = async (
  ids: string[],
  type: StremioMetaType
): Promise<StremioMetaPreview[]> => {
  if (ids.length === 0) return [];

  const itemType = type === "movie" ? ItemType.movie : ItemType.series;
  const metadataType = type === "movie" ? ("movie" as const) : ("series" as const);

  const [items, metadata, rpdbKey] = await Promise.all([
    prisma.item.findMany({
      where: { type: itemType, imdbId: { in: ids } },
      select: { imdbId: true, title: true },
    }),
    prisma.metadata.findMany({
      where: { imdbId: { in: ids }, type: metadataType },
      select: { imdbId: true, name: true, poster: true, year: true, description: true, genres: true, rating: true },
    }),
    getRpdbApiKey(),
  ]);

  const titleByImdbId = new Map(items.map((item) => [item.imdbId, item.title?.trim() ?? ""]));
  const metadataByImdbId = new Map(metadata.map((entry) => [entry.imdbId, entry]));

  // Without a metadata row these metas carry no poster, year, or genres — repair
  // them in the background so the catalog fills in on the next request.
  const missing = ids.filter((id) => !metadataByImdbId.has(id));
  if (missing.length > 0) {
    backfillMissingMetadata(missing.map((imdbId) => ({ imdbId, type: metadataType })));
  }

  return ids.map((id) => {
    const meta = metadataByImdbId.get(id);
    return {
      id,
      type,
      // TMDB's name first, as the website's lists show it: the stored title is whatever a client sent.
      name: meta?.name || titleByImdbId.get(id) || id,
      poster: withRpdbPoster(id, meta?.poster, rpdbKey) ?? undefined,
      year: meta?.year ?? undefined,
      description: meta?.description ?? undefined,
      genres: meta?.genres ?? [],
      rating: meta?.rating ?? undefined,
    };
  });
};

const sortMetasByName = <T extends { name: string }>(metas: T[]): T[] =>
  [...metas].sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: "base" }));

// The watchlist catalog sorts by the metadata `name`, which lives on Metadata
// rather than ListItem — so the sort (and therefore the `limit` slice) can only
// happen after hydration, and every item in the list has to be hydrated to
// produce the alphabetically-first page. That is a deliberate trade: keeping
// exact ordering costs work proportional to list size.
//
// This cap bounds that work. A watchlist longer than the cap alphabetizes only
// its most recently added items, which at personal-tracker scale (hundreds of
// items, not thousands) never happens. It exists so a pathological list can't
// turn a single Stremio catalog refresh — an unauthenticated route any client
// can hit repeatedly — into thousands of metadata lookups plus a TMDB backfill
// burst. A custom list page is capped at it too.
const CATALOG_SCAN_LIMIT = 1000;

const fetchListItemIds = async (listId: string, type: StremioMetaType) => {
  const listItems = await prisma.listItem.findMany({
    where: { listId, type: type === "movie" ? ListItemType.movie : ListItemType.series },
    select: { imdbId: true },
    orderBy: { addedAt: "desc" },
    take: CATALOG_SCAN_LIMIT,
  });
  return listItems.map((item) => item.imdbId);
};

export const getWatchlistMetas = async (type: StremioMetaType, limit: number, profileId: string) => {
  const watchlist = await getDefaultWatchlist(profileId);
  const ids = await fetchListItemIds(watchlist.id, type);
  const metas = await buildMetasFromIds(ids, type);
  return sortMetasByName(metas).slice(0, limit);
};

export const getRecentMetas = async (type: StremioMetaType, limit: number, profileId: string) => {
  if (type === "movie") {
    const grouped = await prisma.watchEvent.groupBy({
      by: ["imdbId"],
      where: { type: "movie", profileId },
      _max: { watchedAt: true },
      orderBy: { _max: { watchedAt: "desc" } },
      take: limit,
    });
    return buildMetasFromIds(grouped.map((e) => e.imdbId), type);
  }

  const grouped = await prisma.watchEvent.groupBy({
    by: ["seriesImdbId"],
    where: { type: "episode", seriesImdbId: { not: null }, profileId },
    _max: { watchedAt: true },
    orderBy: { _max: { watchedAt: "desc" } },
    take: limit,
  });

  const ids = grouped
    .map((e) => e.seriesImdbId)
    .filter((id): id is string => Boolean(id));

  return buildMetasFromIds(ids, type);
};

export const getContinueMetas = async (limit: number, profileId: string): Promise<ContinueMetaPreview[]> => {
  const allProgress = await prisma.seriesProgress.findMany({
    where: { profileId },
    orderBy: { lastWatchedAt: "desc" },
    select: { seriesImdbId: true, lastSeason: true, lastEpisode: true, lastWatchedAt: true },
  });

  const droppedIds = await getDroppedSeriesIds(profileId, allProgress.map((p) => p.seriesImdbId));
  const seriesProgress = allProgress.filter((p) => !droppedIds.has(p.seriesImdbId)).slice(0, limit);

  const metas = await buildMetasFromIds(
    seriesProgress.map((p) => p.seriesImdbId),
    "series"
  );

  const progressBySeriesId = new Map(
    seriesProgress.map((p) => [p.seriesImdbId, p])
  );

  return metas
    .map((meta) => {
      const progress = progressBySeriesId.get(meta.id);
      if (!progress) return null;
      return {
        ...meta,
        extension: { season: progress.lastSeason, episode: progress.lastEpisode },
        lastWatched: {
          season: progress.lastSeason,
          episode: progress.lastEpisode,
          lastWatchedAt: progress.lastWatchedAt.toISOString(),
        },
      };
    })
    .filter((meta): meta is ContinueMetaPreview => Boolean(meta));
};

// A custom list is served in its own sort (#1190): the one picked on the
// website's list view, "My order" (arranged rows by position, then the
// never-arranged ones newest first) unless another was. The order ends in the
// row's unique key so ties come back the same way every time. The database
// sorts and slices it and only the page served is hydrated.
//
// `skip` pages further into the list: the TV app asks for a long list's later
// titles a page at a time.
export const getCustomListMetas = async (
  listId: string,
  type: StremioMetaType,
  limit: number,
  skip = 0,
  sortMode: ListSortMode = ListSortMode.manual
) => {
  const itemType = type === "movie" ? ListItemType.movie : ListItemType.series;
  const take = Math.min(limit, CATALOG_SCAN_LIMIT);
  const orderBy = listItemOrderBy(sortMode);
  const listItems = orderBy
    ? await prisma.listItem.findMany({
        where: { listId, type: itemType },
        select: { imdbId: true },
        orderBy,
        take,
        ...(skip > 0 ? { skip } : {}),
      })
    : await orderedListItemKeys(listId, sortMode, { type: itemType, limit: take, skip });
  // buildMetasFromIds answers in the order it is asked.
  return buildMetasFromIds(
    listItems.map((item) => item.imdbId),
    type
  );
};
