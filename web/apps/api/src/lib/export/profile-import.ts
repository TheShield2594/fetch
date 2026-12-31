/** Reading one profile's backup into a profile: checking it, then writing it (#1436). */

import { ItemType, ListItemType, ListKind, ListSortMode, MetadataType, Prisma, WatchEventType } from "@prisma/client";
import { isListSortMode } from "../list-sort.js";
import type { FastifyRequest } from "fastify";
import { prisma } from "../prisma.js";
import { hasParentalAuthority, invalidateProfileCache } from "../profile.js";
import { writeProfileGuarded } from "../parental-write.js";
import { parseProfileAttributes, type ProfileAttributeUpdate } from "../profile-view.js";
import { type KidsRulesWrite } from "../kids-rules.js";
import { batchUpsertSeriesProgressIfNewer } from "../series-progress.js";
import type { SeriesProgressCandidate } from "../types.js";
import { getDefaultWatchlist } from "../watchlist.js";
import { batchUpsertWatchEvents, type WatchEventInput } from "../batch-watch-events.js";
import { batchUpsertRatings, type RatingInput } from "../batch-ratings.js";
import { importPlaybackProgress, MAX_PLAYBACK_SECONDS, type PlaybackImportRow } from "../playback.js";
import {
  boundedInt,
  boundedNumber,
  isRecord,
  MAX_EPISODE,
  MAX_IMPORT_ROWS,
  MAX_NOTE_LENGTH,
  MAX_PLAYS,
  MAX_RATING,
  MAX_SEASON,
  MIN_RATING,
  tooManyRowsMessage,
} from "../import-validation.js";
import { droppedSeriesKey } from "../dropped-shows.js";
import { MAX_TV_SETTINGS_BYTES, opaqueDocumentProblem } from "../profile-document.js";
import { sealDocument } from "../sealed-document.js";
import { SECRET_CONTEXT } from "../secret-box.js";
import { MAX_HOME_ROWS, listRowKey, parseRowKey, pruneRows, readStoredRows, type StoredRow } from "../home-layout.js";
import {
  EXPORT_VERSION,
  type ExportPayload,
  IMPORTABLE_VERSIONS,
  IMPORT_TRANSACTION_MAX_WAIT_MS,
  IMPORT_TRANSACTION_TIMEOUT_MS,
  MAX_LIST_DESCRIPTION,
  MAX_LIST_NAME,
  MAX_LIST_POSITION,
  MAX_TAGGED_ID,
  MAX_TAG_NAME,
  importCollections,
  isString,
  normalizeImdbId,
  parseDate,
} from "./format.js";

const emptyImportSummary = () => ({
  lists: 0,
  listItems: 0,
  watchEvents: 0,
  seriesProgress: 0,
  ratings: 0,
  playback: 0,
  collections: 0,
  profileSettings: false,
  // Parental fields in the file that would have lifted this profile's
  // limits, left out because the request had no authority to lift them.
  parentalLimitsSkipped: [] as string[],
  tags: 0,
  taggedItems: 0,
  droppedShows: 0,
  tvSettings: false,
  homeLayout: false,
});

/** What `POST /import` answers with: how much of the file landed. */
export type ImportSummary = ReturnType<typeof emptyImportSummary>;

/** Why a file can't be imported, as the status and body `POST /import` answers with. */
export type ImportRefusal = { ok: false; status: 400 | 413 | 500; body: { error: string; code?: string } };

type ListInput = {
  exportedId: string | null;
  name: string;
  kind: ListKind;
  description: string | null;
  sortMode: ListSortMode | null;
  items: { type: ListItemType; imdbId: string; addedAt: Date; position: number | null }[];
};

// Tags merge by name, as POST /tags/assign does: a tag the profile already
// has gains the file's titles, and one it hasn't is created.
type TagInput = { createdAt: Date; items: Map<string, { type: ItemType; imdbId: string; createdAt: Date }> };

/** A file read and checked, ready to write into a profile. */
export type PreparedImport = {
  /** The counts known from reading the file; the writes fill in the rest. */
  readCounts: Pick<ImportSummary, "watchEvents" | "seriesProgress" | "ratings">;
  listInputs: ListInput[];
  watchEventInputs: WatchEventInput[];
  progressInputs: { seriesImdbId: string; incoming: SeriesProgressCandidate }[];
  ratingInputs: RatingInput[];
  playbackInputs: PlaybackImportRow[];
  tagInputs: Map<string, TagInput>;
  droppedInputs: Map<string, Date>;
  tvSettings: Prisma.InputJsonValue | null;
  homeRows: StoredRow[];
  settingsData: ProfileAttributeUpdate;
  /**
   * Why the file's profile settings can't be read, or null. `POST /import`
   * restores none of them then, as it always has; the account import refuses
   * the entry, so a profile it creates is never made without its limits.
   */
  settingsProblem: string | null;
  /** The file's kids rules, which only a profile the account import creates takes. */
  kidsRules: KidsRulesWrite | undefined;
  collections: unknown;
};

/**
 * Reads and checks one profile's backup without writing anything, so a file
 * (or every entry of an account file) is refused before the first write.
 */
export const prepareProfileImport = (payload: unknown): ImportRefusal | { ok: true; prepared: PreparedImport } => {
  const body = payload as Partial<ExportPayload> | null;

  if (!body || typeof body !== "object" || !IMPORTABLE_VERSIONS.includes(body.version)) {
    return { ok: false, status: 400, body: { error: `Expected an export payload with version 1 or ${EXPORT_VERSION}` } };
  }

  // Every collection is capped independently. `MAX_BODY_SIZE_MB` bounds the
  // bytes, but minimal JSON objects pack far more rows into those bytes than
  // any real library holds, and each row is database work.
  const collections = {
    lists: Array.isArray(body.lists) ? body.lists : [],
    watchEvents: Array.isArray(body.watchEvents) ? body.watchEvents : [],
    seriesProgress: Array.isArray(body.seriesProgress) ? body.seriesProgress : [],
    ratings: Array.isArray(body.ratings) ? body.ratings : [],
    playback: Array.isArray(body.playback) ? body.playback : [],
    tags: Array.isArray(body.tags) ? (body.tags as unknown[]) : [],
    droppedShows: Array.isArray(body.droppedShows) ? (body.droppedShows as unknown[]) : [],
  };
  const collectionLabels: Record<keyof typeof collections, string> = {
    lists: "lists",
    watchEvents: "watch events",
    seriesProgress: "series progress rows",
    ratings: "ratings",
    playback: "resume points",
    tags: "tags",
    droppedShows: "dropped shows",
  };
  const tooMany = (label: string): ImportRefusal => ({
    ok: false,
    status: 413,
    body: { error: tooManyRowsMessage(label), code: "too_many_rows" },
  });
  for (const [name, rows] of Object.entries(collections)) {
    if (rows.length > MAX_IMPORT_ROWS) return tooMany(collectionLabels[name as keyof typeof collections]);
  }
  const nestedCount = (rows: unknown[]) =>
    rows.reduce<number>((total, row) => total + (isRecord(row) && Array.isArray(row.items) ? row.items.length : 0), 0);
  if (nestedCount(collections.lists) > MAX_IMPORT_ROWS) return tooMany("list items");
  if (nestedCount(collections.tags) > MAX_IMPORT_ROWS) return tooMany("tagged titles");

  const summary = { watchEvents: 0, seriesProgress: 0, ratings: 0 };

  const listInputs: ListInput[] = [];
  for (const list of collections.lists) {
    if (!isRecord(list) || !isString(list.name) || !Object.values(ListKind).includes(list.kind)) continue;
    const items = (Array.isArray(list.items) ? list.items : []).flatMap((item: unknown) => {
      if (!isRecord(item) || !Object.values(ListItemType).includes(item.type as ListItemType)) return [];
      const imdbId = normalizeImdbId(item.imdbId);
      if (!imdbId) return [];
      return [
        {
          type: item.type as ListItemType,
          imdbId,
          addedAt: parseDate(item.addedAt) ?? new Date(),
          position: item.position == null ? null : boundedInt(item.position, 0, MAX_LIST_POSITION),
        },
      ];
    });
    listInputs.push({
      exportedId: isString(list.id) ? list.id : null,
      name: list.name.trim().slice(0, MAX_LIST_NAME),
      kind: list.kind,
      // Longer than the website lets anyone type only if the file was edited
      // by hand; it is cut to fit rather than costing the list its items.
      description: isString(list.description) ? list.description.trim().slice(0, MAX_LIST_DESCRIPTION) : null,
      // Absent from files made before lists had a sort of their own.
      sortMode: isListSortMode(list.sortMode) ? list.sortMode : null,
      items,
    });
  }

  const watchEventInputs: WatchEventInput[] = [];
  for (const event of collections.watchEvents) {
    if (!isRecord(event) || !Object.values(WatchEventType).includes(event.type)) continue;
    const imdbId = normalizeImdbId(event.imdbId);
    if (!imdbId) continue;
    const watchedAt = parseDate(event.watchedAt);
    if (!watchedAt) continue;

    // A present-but-unusable season/episode (fractional, or past what the
    // 32-bit column holds) drops the event rather than being nulled out —
    // nulling would silently change which episode the row refers to.
    const season = event.season == null ? null : boundedInt(event.season, 0, MAX_SEASON);
    const episode = event.episode == null ? null : boundedInt(event.episode, 0, MAX_EPISODE);
    if ((event.season != null && season === null) || (event.episode != null && episode === null)) continue;

    const seriesImdbId = normalizeImdbId(event.seriesImdbId);
    if (event.seriesImdbId != null && !seriesImdbId) continue;

    watchEventInputs.push({
      type: event.type,
      imdbId,
      seriesImdbId,
      season,
      episode,
      watchedAt,
      plays: boundedInt(event.plays, 1, MAX_PLAYS) ?? 1,
      note: isString(event.note) ? event.note.slice(0, MAX_NOTE_LENGTH) : null,
    });
    summary.watchEvents += 1;
  }

  const progressInputs: { seriesImdbId: string; incoming: SeriesProgressCandidate }[] = [];
  for (const sp of collections.seriesProgress) {
    if (!isRecord(sp)) continue;
    const seriesImdbId = normalizeImdbId(sp.seriesImdbId);
    const lastSeason = boundedInt(sp.lastSeason, 0, MAX_SEASON);
    const lastEpisode = boundedInt(sp.lastEpisode, 0, MAX_EPISODE);
    if (!seriesImdbId || lastSeason === null || lastEpisode === null) continue;
    const lastWatchedAt = parseDate(sp.lastWatchedAt);
    if (!lastWatchedAt) continue;

    progressInputs.push({ seriesImdbId, incoming: { lastSeason, lastEpisode, lastWatchedAt } });
    summary.seriesProgress += 1;
  }

  const ratingInputs: RatingInput[] = [];
  for (const rating of collections.ratings) {
    if (!isRecord(rating)) continue;
    const imdbId = normalizeImdbId(rating.imdbId);
    const value = boundedNumber(rating.rating, MIN_RATING, MAX_RATING);
    if (
      !imdbId ||
      value === null ||
      (rating.type !== "movie" &&
        rating.type !== "series" &&
        rating.type !== "season" &&
        rating.type !== "episode")
    ) {
      continue;
    }
    const type = rating.type as MetadataType;
    // Season and episode ratings are located by a season, episode ratings
    // also by an episode; movie and series ratings pin both to 0, as the
    // column defaults do. A rating whose type needs one of those numbers and
    // hasn't got a usable one is dropped, not filed under season 0 — that is
    // Specials, a real season, and would land the rating on something else.
    // Same rule POST /ratings applies.
    const carriesSeason = type === "season" || type === "episode";
    if (carriesSeason && rating.season == null) continue;
    if (type === "episode" && rating.episode == null) continue;
    const season = carriesSeason ? boundedInt(rating.season, 0, MAX_SEASON) : 0;
    const episode = type === "episode" ? boundedInt(rating.episode, 0, MAX_EPISODE) : 0;
    if (season === null || episode === null) continue;

    ratingInputs.push({
      type,
      imdbId,
      season,
      episode,
      rating: value,
      ratedAt: parseDate(rating.ratedAt) ?? new Date(),
      note: isString(rating.note) ? rating.note.slice(0, MAX_NOTE_LENGTH) : null,
    });
    summary.ratings += 1;
  }

  const playbackInputs: PlaybackImportRow[] = [];
  for (const point of collections.playback) {
    if (!isRecord(point) || !Object.values(WatchEventType).includes(point.type)) continue;
    const imdbId = normalizeImdbId(point.imdbId);
    const progress = boundedNumber(point.progress, 0, 100);
    const pausedAt = parseDate(point.pausedAt);
    if (!imdbId || progress === null || !pausedAt) continue;

    // An episode is only a resume point with both numbers — the same rule
    // PUT /playback applies — and a film ignores whatever it was handed.
    const isEpisode = point.type === WatchEventType.episode;
    const season = isEpisode ? boundedInt(point.season, 0, MAX_SEASON) : null;
    const episode = isEpisode ? boundedInt(point.episode, 0, MAX_EPISODE) : null;
    if (isEpisode && (season === null || episode === null)) continue;

    // Unusable seconds are dropped rather than the point: the percentage is
    // still a place to resume from, just a less exact one.
    let positionSeconds = point.positionSeconds == null ? null : boundedInt(point.positionSeconds, 0, MAX_PLAYBACK_SECONDS);
    let durationSeconds = point.durationSeconds == null ? null : boundedInt(point.durationSeconds, 1, MAX_PLAYBACK_SECONDS);
    if (positionSeconds !== null && durationSeconds !== null && positionSeconds > durationSeconds) {
      positionSeconds = null;
      durationSeconds = null;
    }

    playbackInputs.push({
      target: { type: point.type, imdbId, season, episode },
      progress,
      positionSeconds,
      durationSeconds,
      pausedAt,
    });
  }

  // A tagged title's id is kept as written, since tagging never required a
  // known id.
  const tagInputs = new Map<string, TagInput>();
  for (const tag of collections.tags) {
    if (!isRecord(tag) || !isString(tag.name)) continue;
    const name = tag.name.trim();
    if (name.length > MAX_TAG_NAME) continue;
    const entry = tagInputs.get(name) ?? { createdAt: parseDate(tag.createdAt) ?? new Date(), items: new Map() };
    for (const item of Array.isArray(tag.items) ? tag.items : []) {
      if (!isRecord(item) || !Object.values(ItemType).includes(item.type as ItemType) || !isString(item.imdbId)) continue;
      const imdbId = item.imdbId.trim();
      if (imdbId.length > MAX_TAGGED_ID) continue;
      const type = item.type as ItemType;
      entry.items.set(`${type}:${imdbId}`, { type, imdbId, createdAt: parseDate(item.createdAt) ?? new Date() });
    }
    tagInputs.set(name, entry);
  }

  const droppedInputs = new Map<string, Date>();
  for (const show of collections.droppedShows) {
    if (!isRecord(show)) continue;
    const imdbId = normalizeImdbId(show.imdbId);
    if (imdbId) droppedInputs.set(imdbId, parseDate(show.droppedAt) ?? new Date());
  }

  // Checked the way PUT /profiles/:id/settings/tv checks it: the API doesn't
  // read the TV's settings, only bounds them.
  const tvSettings =
    isRecord(body.tvSettings) && opaqueDocumentProblem(body.tvSettings, MAX_TV_SETTINGS_BYTES) === null
      ? (body.tvSettings as Prisma.InputJsonValue)
      : null;
  const homeRows = readStoredRows(body.homeLayout).slice(0, MAX_HOME_ROWS);

  // Profile settings are restored as they were: an import is the profile
  // coming back, appearance and parental limit included. Lifting a limit is
  // still a grown-up's call, as on PATCH /profiles/:id and a TV's sync: a
  // kids profile restoring a file cannot use it to turn kids mode off, raise
  // its rating cap or let unrated titles in. Those fields are left out (a
  // tightening still applies) and the rest of the settings restore.
  const settings = parseProfileAttributes(isRecord(body.profile) ? body.profile.settings : undefined);
  const settingsData: ProfileAttributeUpdate = settings.ok ? settings.data : {};

  return {
    ok: true,
    prepared: {
      readCounts: summary,
      listInputs,
      watchEventInputs,
      progressInputs,
      ratingInputs,
      playbackInputs,
      tagInputs,
      droppedInputs,
      tvSettings,
      homeRows,
      settingsData,
      settingsProblem: settings.ok ? null : settings.error,
      kidsRules: settings.ok ? settings.kidsRules : undefined,
      collections: body.collections,
    },
  };
};

/**
 * Writes a prepared file into `profileId` through `tx`, merging: nothing the
 * profile holds is deleted, and rows it already has are skipped. Throws on a
 * database error, for the caller's transaction to roll back.
 */
export const writeProfileImport = async (
  request: FastifyRequest,
  profileId: string,
  prepared: PreparedImport,
  tx: Prisma.TransactionClient,
  options: {
    /**
     * Whether the file's profile settings (appearance, parental limits) are
     * restored over the profile's own. The account import passes false: a
     * profile it creates already has them, and one it merges into keeps its own.
     */
    restoreSettings?: boolean;
  } = {}
): Promise<{ summary: ImportSummary; profileRestored: boolean }> => {
  const {
    listInputs,
    watchEventInputs,
    progressInputs,
    ratingInputs,
    playbackInputs,
    tagInputs,
    droppedInputs,
    tvSettings,
    homeRows,
    settingsData,
  } = prepared;
  const summary: ImportSummary = { ...emptyImportSummary(), ...prepared.readCounts };
  let profileRestored = false;

  // Exported list id → the list it was restored into, for collections
  // and the Home layout below.
  const restoredListIds = new Map<string, string>();

  for (const list of listInputs) {
    let created = false;
    const targetList =
      list.kind === ListKind.watchlist
        ? await getDefaultWatchlist(profileId, tx)
        : await (async () => {
            const existing = await tx.list.findFirst({
              where: { profileId, kind: ListKind.custom, name: list.name },
            });
            if (existing) return existing;
            created = true;
            summary.lists += 1;
            return tx.list.create({
              data: {
                profileId,
                kind: ListKind.custom,
                name: list.name,
                description: list.description,
                ...(list.sortMode ? { sortMode: list.sortMode } : {}),
              },
            });
          })();

    if (list.exportedId) restoredListIds.set(list.exportedId, targetList.id);

    // A description fills in a list that has none; one written here
    // since the backup was taken is newer than the file's.
    if (!created && list.description && !targetList.description) {
      await tx.list.update({ where: { id: targetList.id }, data: { description: list.description } });
    }
    // Likewise a sort fills in a list still in My order, the default.
    if (!created && list.sortMode && targetList.sortMode === ListSortMode.manual) {
      await tx.list.update({ where: { id: targetList.id }, data: { sortMode: list.sortMode } });
    }

    if (list.items.length === 0) continue;
    // The file's order is only applied to a list nobody has arranged
    // here. Positions are a single sequence per list, so mixing the
    // file's into an existing arrangement would interleave the two at
    // random; instead the file's titles join it unarranged, after the
    // arranged ones, as a title added from the website does.
    const arranged =
      !created &&
      (await tx.listItem.count({ where: { listId: targetList.id, position: { not: null } } })) > 0;
    const { count } = await tx.listItem.createMany({
      data: list.items.map((item) => ({
        listId: targetList.id,
        type: item.type,
        imdbId: item.imdbId,
        addedAt: item.addedAt,
        position: arranged ? null : item.position,
      })),
      skipDuplicates: true,
    });
    summary.listItems += count;
    // Titles the list already held were skipped above and kept no
    // position, which would put them out of the file's order (after
    // the ones it placed). An unarranged list takes the file's order
    // for those too.
    if (!created && !arranged) {
      for (const item of list.items) {
        if (item.position == null) continue;
        await tx.listItem.updateMany({
          where: { listId: targetList.id, type: item.type, imdbId: item.imdbId, position: null },
          data: { position: item.position },
        });
      }
    }
  }

  await batchUpsertWatchEvents(profileId, watchEventInputs, request.log, tx);
  await batchUpsertSeriesProgressIfNewer(profileId, progressInputs, tx);
  await batchUpsertRatings(profileId, ratingInputs, tx);

  // After the watch events, on purpose: a point for a title the file
  // also shows as watched since is one the import must not bring back,
  // and `importPlaybackProgress` can only see those watches once they
  // are in.
  summary.playback = await importPlaybackProgress(profileId, playbackInputs, tx);

  if (tagInputs.size > 0) {
    const names = [...tagInputs.keys()];
    const created = await tx.tag.createMany({
      data: names.map((name) => ({ profileId, name, createdAt: tagInputs.get(name)!.createdAt })),
      skipDuplicates: true,
    });
    summary.tags = created.count;
    const tags = await tx.tag.findMany({ where: { profileId, name: { in: names } }, select: { id: true, name: true } });
    const items = tags.flatMap((tag) =>
      [...(tagInputs.get(tag.name)?.items.values() ?? [])].map((item) => ({ tagId: tag.id, ...item }))
    );
    if (items.length > 0) {
      summary.taggedItems = (await tx.itemTag.createMany({ data: items, skipDuplicates: true })).count;
    }
  }

  // A show dropped in the file is dropped here too; one already
  // dropped keeps the date it was dropped on.
  if (droppedInputs.size > 0) {
    const dropped = await tx.kV.createMany({
      data: [...droppedInputs].map(([imdbId, droppedAt]) => ({
        key: droppedSeriesKey(profileId, imdbId),
        value: "true",
        updatedAt: droppedAt,
      })),
      skipDuplicates: true,
    });
    summary.droppedShows = dropped.count;
  }

  if (options.restoreSettings !== false && Object.keys(settingsData).length > 0) {
    // The check and the write are one step (lib/parental-write.ts), so
    // a grown-up tightening the limits mid-import can't be undone by it.
    const restored = await writeProfileGuarded(profileId, settingsData, {
      // Asked at the write, through the transaction's own connection, so
      // the answer is current for the limits being checked and the
      // transaction never waits on a second connection from the pool.
      // The acting profile's row is locked there too, so a PIN set on
      // it before the import commits waits rather than slips in (#678).
      checkAuthority: () => hasParentalAuthority(request, tx, { lockIn: tx, lockTarget: profileId }),
      client: tx,
    });
    if (restored.status === "ok") {
      summary.profileSettings = restored.profile !== undefined;
      summary.parentalLimitsSkipped = restored.skipped;
      profileRestored = restored.profile !== undefined;
    }
  }

  summary.collections = await importCollections(profileId, prepared.collections, restoredListIds, tx);

  // The TV settings and the Home layout are each one document that a
  // TV keeps in step with its own copy, so there is nothing to merge
  // into: they are restored onto a profile that has none yet, and a
  // profile that has one keeps it, as it keeps its collections. Version
  // 1 is what a first write gets, so a TV pulls them like any other.
  const updatedAt = new Date();
  if (tvSettings) {
    const written = await tx.profileDocument.createMany({
      data: [{ profileId, kind: "tv-settings", document: sealDocument(SECRET_CONTEXT.profileTvSettings, tvSettings), version: 1, updatedAt }],
      skipDuplicates: true,
    });
    summary.tvSettings = written.count > 0;
  }

  if (homeRows.length > 0) {
    // A list row follows its list to the id it was restored under, and
    // one whose list wasn't in the file is dropped. Addon and
    // collection rows are kept as they are: the addons aren't in the
    // file, and a row for one not installed is skipped when the layout
    // is read, until the addon is installed again and its row comes
    // back in place.
    const remapped = homeRows.map((row): StoredRow => {
      const parsed = parseRowKey(row.key);
      const restored = parsed.source === "list" ? restoredListIds.get(parsed.listId) : undefined;
      return restored ? { ...row, key: listRowKey(restored) } : row;
    });
    const rows = pruneRows(remapped, {
      sources: [],
      installedAddonIds: new Set(),
      hasUnidentifiedAddon: true,
      listIds: new Set(restoredListIds.values()),
      collectionIds: null,
    });
    if (rows.length > 0) {
      const written = await tx.profileDocument.createMany({
        data: [{ profileId, kind: "home-layout", document: { rows }, version: 1, updatedAt }],
        skipDuplicates: true,
      });
      summary.homeLayout = written.count > 0;
    }
  }

  return { summary, profileRestored };
};

/**
 * Imports one profile's backup into `profileId`, as `POST /import` does. Given
 * `tx`, the writes join that transaction and a database error is thrown for its
 * owner to handle; otherwise they run in a transaction of their own, and a
 * failure answers as "nothing was saved".
 */
export const importIntoProfile = async (
  request: FastifyRequest,
  profileId: string,
  payload: unknown,
  tx?: Prisma.TransactionClient
): Promise<ImportRefusal | { ok: true; summary: ImportSummary }> => {
  const read = prepareProfileImport(payload);
  if (!read.ok) return read;
  if (tx) {
    const { summary } = await writeProfileImport(request, profileId, read.prepared, tx);
    return { ok: true, summary };
  }

  // Every write happens in one transaction, so a file that fails partway —
  // a database error, a timeout, the process going away — leaves the profile
  // as it was rather than half restored. Nothing here reaches outside the
  // database, which is what makes that possible; addons, which would need
  // their manifests fetched, are not in the file (see `EXPORT_VERSION`).
  let written: { summary: ImportSummary; profileRestored: boolean };
  try {
    written = await prisma.$transaction((client) => writeProfileImport(request, profileId, read.prepared, client), {
      maxWait: IMPORT_TRANSACTION_MAX_WAIT_MS,
      timeout: IMPORT_TRANSACTION_TIMEOUT_MS,
    });
  } catch (error) {
    request.log.error({ err: error }, "Import failed and was rolled back");
    return {
      ok: false,
      status: 500,
      body: {
        error: "The import failed, so nothing from the file was saved. Try again in a moment.",
        code: "import_failed",
      },
    };
  }

  // Only once the writes are committed: a cache refilled from rows that
  // were then rolled back would show a profile that never existed.
  if (written.profileRestored) invalidateProfileCache();

  return { ok: true, summary: written.summary };
};
