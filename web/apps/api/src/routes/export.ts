import { ItemType, ListItemType, ListKind, ListSortMode, MetadataType, Prisma, WatchEventType } from "@prisma/client";
import { isListSortMode } from "../lib/list-sort.js";
import type { FastifyPluginAsync, FastifyRequest } from "fastify";
import { prisma } from "../lib/prisma.js";
import {
  hasParentalAuthority,
  invalidateProfileCache,
  mayEditProfile,
  PARENTAL_AUTHORITY_RESPONSE,
  resolveProfile,
} from "../lib/profile.js";
import { createProfileForRequest } from "../lib/profile-create.js";
import { accountScope } from "../lib/request-auth.js";
import { findAdminAccountId } from "../lib/sessions.js";
import { writeProfileGuarded } from "../lib/parental-write.js";
import { parseProfileAttributes, PROFILE_VIEW_SELECT, type ProfileAttributeUpdate } from "../lib/profile-view.js";
import { type KidsRulesView, type KidsRulesWrite, toKidsRulesView } from "../lib/kids-rules.js";
import { type CollectionJson, validateCollections } from "../lib/collections.js";
import { batchUpsertSeriesProgressIfNewer } from "../lib/series-progress.js";
import type { SeriesProgressCandidate } from "../lib/types.js";
import { getDefaultWatchlist } from "../lib/watchlist.js";
import { batchUpsertWatchEvents, type WatchEventInput } from "../lib/batch-watch-events.js";
import { batchUpsertRatings, type RatingInput } from "../lib/batch-ratings.js";
import { importPlaybackProgress, MAX_PLAYBACK_SECONDS, type PlaybackImportRow } from "../lib/playback.js";
import {
  boundedInt,
  boundedNumber,
  isRecord,
  MAX_EPISODE,
  MAX_IMPORT_ROWS,
  MAX_PLAYS,
  MAX_RATING,
  MAX_SEASON,
  MIN_RATING,
  tooManyRowsMessage,
} from "../lib/import-validation.js";
import { normalizeContentId } from "../lib/content-id.js";
import { droppedSeriesKey } from "../lib/dropped-shows.js";
import { MAX_TV_SETTINGS_BYTES, opaqueDocumentProblem } from "../lib/profile-document.js";
import {
  MAX_HOME_ROWS,
  listRowKey,
  parseRowKey,
  pruneRows,
  readStoredRows,
  type StoredRow,
} from "../lib/home-layout.js";
import { requireProfileId } from "../lib/request-profile.js";

// A backup restores every title it holds, including those known by a prefixed
// id rather than an IMDb one (lib/content-id.ts), so the ids it accepts are the
// ones the rest of the API keys titles by.
const normalizeImdbId = normalizeContentId;

/**
 * Version 2 added list descriptions, each list item's place in the list's
 * manual order, tags, dropped shows, the TV settings and the Home layout.
 * Version 1 files are still read: they have none of those, and import exactly
 * as they did before.
 *
 * The profile's addons are not in either version. A manifest URL often
 * carries a debrid or account key in its path, which is why it is encrypted at
 * rest (lib/secret-box.ts), and a backup is a file that gets copied around and
 * left in download folders. Installing them again also means fetching each
 * manifest, which an import shouldn't depend on. The Home layout keeps their
 * rows, so their order comes back once they are reinstalled.
 */
const EXPORT_VERSION = 2;
const IMPORTABLE_VERSIONS: readonly unknown[] = [1, 2];

/**
 * Long enough for a file at every row cap to land, short of holding a
 * connection forever. Each statement still has `DATABASE_STATEMENT_TIMEOUT_MS`.
 */
const IMPORT_TRANSACTION_TIMEOUT_MS = 10 * 60_000;
const IMPORT_TRANSACTION_MAX_WAIT_MS = 10_000;

/** The caps PATCH /lists/:id and POST /tags put on what a person types. */
const MAX_LIST_DESCRIPTION = 280;
const MAX_TAG_NAME = 50;
/** The largest position the 32-bit column holds. */
const MAX_LIST_POSITION = 2_147_483_647;
/** A tagged title's id is free text on POST /tags/assign; this is only a sanity bound. */
const MAX_TAGGED_ID = 300;

/**
 * Credentials the TV keeps out of its settings document
 * (`credentialProfileSettingsKeys` in its ProfileSettingsSyncService). A
 * document written by an older TV could still hold one, and a backup file is
 * no place for a key, so the export drops them whatever the document says.
 */
const TV_SETTINGS_CREDENTIAL_KEYS: Record<string, readonly string[]> = {
  mdblist_settings: ["mdblist_api_key"],
  animeskip_settings: ["animeskip_client_id"],
};

interface ExportListItem {
  type: ListItemType;
  imdbId: string;
  addedAt: string;
  /** Its place in the list's manual order; null when the list was never arranged around it. */
  position?: number | null | undefined;
}

interface ExportList {
  /** The list's id here, so a collection's website-list source can be pointed at the restored list. */
  id?: string | undefined;
  name: string;
  description?: string | null | undefined;
  kind: ListKind;
  items: ExportListItem[];
}

interface ExportTag {
  name: string;
  createdAt: string;
  items: { type: ItemType; imdbId: string; createdAt: string }[];
}

interface ExportDroppedShow {
  imdbId: string;
  droppedAt: string;
}

interface ExportWatchEvent {
  type: WatchEventType;
  imdbId: string;
  seriesImdbId: string | null;
  season: number | null;
  episode: number | null;
  watchedAt: string;
  plays: number;
  note?: string | null;
}

interface ExportSeriesProgress {
  seriesImdbId: string;
  lastSeason: number;
  lastEpisode: number;
  lastWatchedAt: string;
}

interface ExportRating {
  imdbId: string;
  type: string;
  season?: number | undefined;
  episode?: number | undefined;
  rating: number;
  note?: string | null | undefined;
  ratedAt: string;
}

/**
 * A resume point. Episodes carry the series id as `imdbId`, as watch events
 * do. Added without bumping `EXPORT_VERSION`: a file from before it simply has
 * no `playback`, which imports as none, and an older build ignores the key.
 */
interface ExportPlayback {
  type: WatchEventType;
  imdbId: string;
  season: number | null;
  episode: number | null;
  progress: number;
  positionSeconds: number | null;
  durationSeconds: number | null;
  pausedAt: string;
}

/**
 * The profile's appearance, sharing and parental settings, and its collections.
 * Added without bumping `EXPORT_VERSION`, like `playback`: an older file has
 * neither and imports without them.
 *
 * `kidsRules` (approved titles only, screen time, bedtime) is only in the
 * account export's entries, where it goes onto a profile the import creates.
 * `GET /export` leaves it out, and `POST /import` never writes it.
 */
type ExportProfile = {
  name: string;
  settings?: (ProfileAttributeUpdate & { kidsRules?: KidsRulesView | undefined }) | undefined;
};

interface ExportPayload {
  version: number;
  exportedAt: string;
  profile: ExportProfile;
  collections?: unknown[] | undefined;
  lists: ExportList[];
  watchEvents: ExportWatchEvent[];
  seriesProgress: ExportSeriesProgress[];
  ratings: ExportRating[];
  playback: ExportPlayback[];
  tags?: ExportTag[] | undefined;
  droppedShows?: ExportDroppedShow[] | undefined;
  /** The TV's settings document as stored, less any credential; null when it has none. */
  tvSettings?: Record<string, unknown> | null | undefined;
  /** The Home rows someone arranged, as stored; null when nobody has. */
  homeLayout?: { rows: StoredRow[] } | null | undefined;
}

const isString = (v: unknown): v is string => typeof v === "string" && v.trim().length > 0;

const parseDate = (v: unknown): Date | null => {
  if (typeof v !== "string") return null;
  const d = new Date(v);
  return Number.isNaN(d.getTime()) ? null : d;
};

/**
 * Adds the exported collections the profile doesn't already have (by id),
 * pointing website-list sources at the lists they were restored into. A file
 * whose collections don't validate is skipped rather than failing the import:
 * collections are the least of what a backup carries.
 */
const importCollections = async (
  profileId: string,
  raw: unknown,
  restoredListIds: Map<string, string>,
  client: Prisma.TransactionClient = prisma
): Promise<number> => {
  if (!Array.isArray(raw) || raw.length === 0) return 0;
  const remapped = raw.map((collection) => remapListSources(collection, restoredListIds));
  const incoming = validateCollections(remapped);
  if (!incoming.ok) return 0;

  const current = await client.profileCollections.findUnique({ where: { profileId } });
  const existing = Array.isArray(current?.collections) ? (current.collections as unknown as CollectionJson[]) : [];
  const existingIds = new Set(existing.map((collection) => collection.id));
  const added = incoming.value.filter((collection) => !existingIds.has(collection.id));
  if (added.length === 0) return 0;

  const merged = [...existing, ...added];
  const checked = validateCollections(merged);
  if (!checked.ok) return 0;
  const collections = checked.value as unknown as Prisma.InputJsonValue;
  const updatedAt = new Date();
  await client.profileCollections.upsert({
    where: { profileId },
    create: { profileId, collections, updatedAt },
    // Bumped, so a TV holding the copy from before the import gets a 412 and
    // merges rather than pushing its own list over what was just restored.
    update: { collections, updatedAt, version: { increment: 1 } },
  });
  return added.length;
};

/** `document` without the credentials listed in `TV_SETTINGS_CREDENTIAL_KEYS`. */
const withoutTvCredentials = (document: Record<string, unknown>): Record<string, unknown> => {
  if (!isRecord(document.features)) return document;
  const features = Object.fromEntries(
    Object.entries(document.features).map(([feature, preferences]) => {
      // Own keys only: the TV may store a feature named after an Object
      // prototype member (`constructor`), which must pass through untouched.
      const credentials = Object.hasOwn(TV_SETTINGS_CREDENTIAL_KEYS, feature) ? TV_SETTINGS_CREDENTIAL_KEYS[feature] : undefined;
      if (!credentials || !isRecord(preferences)) return [feature, preferences];
      return [feature, Object.fromEntries(Object.entries(preferences).filter(([key]) => !credentials.includes(key)))];
    })
  );
  return { ...document, features };
};

const remapListSources = (collection: unknown, restoredListIds: Map<string, string>): unknown => {
  if (!isRecord(collection) || !Array.isArray(collection.folders)) return collection;
  return {
    ...collection,
    folders: collection.folders.map((folder: unknown) => {
      if (!isRecord(folder) || !Array.isArray(folder.sources)) return folder;
      return {
        ...folder,
        sources: folder.sources.map((source: unknown) => {
          if (!isRecord(source) || source.provider !== "fetch" || typeof source.listId !== "string") return source;
          const restored = restoredListIds.get(source.listId);
          return restored ? { ...source, listId: restored } : source;
        }),
      };
    }),
  };
};

/**
 * The active profile's backup, as `GET /export` returns it. The account export
 * (`GET /export/account`) holds one of these for each profile it covers, read
 * through `client` (a transaction, so every read sees one snapshot) and with
 * the profile's kids rules.
 */
export const buildProfileExport = async (
  profileId: string,
  client: Prisma.TransactionClient = prisma,
  options: { kidsRules?: boolean } = {}
): Promise<ExportPayload> => {
  const droppedPrefix = droppedSeriesKey(profileId, "");

  const [
    profile,
    lists,
    watchEvents,
    seriesProgress,
    ratingRows,
    playbackRows,
    collectionsRow,
    tagRows,
    droppedRows,
    documentRows,
  ] = await Promise.all([
    client.profile.findUnique({ where: { id: profileId }, select: PROFILE_VIEW_SELECT }),
    client.list.findMany({
      where: { profileId },
      include: { items: true },
      orderBy: { createdAt: "asc" },
    }),
    client.watchEvent.findMany({ where: { profileId }, orderBy: { watchedAt: "asc" } }),
    client.seriesProgress.findMany({ where: { profileId } }),
    client.rating.findMany({ where: { profileId } }),
    client.playbackProgress.findMany({ where: { profileId }, orderBy: { pausedAt: "asc" } }),
    client.profileCollections.findUnique({ where: { profileId } }),
    client.tag.findMany({ where: { profileId }, include: { items: true }, orderBy: { name: "asc" } }),
    client.kV.findMany({ where: { key: { startsWith: droppedPrefix } }, select: { key: true, updatedAt: true } }),
    client.profileDocument.findMany({
      where: { profileId, kind: { in: ["tv-settings", "home-layout"] } },
      select: { kind: true, document: true },
    }),
  ]);

  const ratings: ExportRating[] = ratingRows.map((row) => ({
    imdbId: row.imdbId,
    type: row.type,
    season: row.type === "season" || row.type === "episode" ? row.season : undefined,
    episode: row.type === "episode" ? row.episode : undefined,
    rating: row.rating,
    note: row.note,
    ratedAt: row.ratedAt.toISOString(),
  }));

  const documentOf = (kind: string) => documentRows.find((row) => row.kind === kind)?.document;
  const tvSettings = documentOf("tv-settings");
  const homeRows = readStoredRows(documentOf("home-layout"));

  const payload: ExportPayload = {
    version: EXPORT_VERSION,
    exportedAt: new Date().toISOString(),
    profile: {
      name: profile?.name ?? "Default",
      ...(profile
        ? {
            settings: {
              avatarColorHex: profile.avatarColorHex,
              avatarId: profile.avatarId,
              profileBackgroundId: profile.profileBackgroundId,
              webTheme: profile.webTheme,
              usesPrimaryAddons: profile.usesPrimaryAddons,
              usesPrimaryPlugins: profile.usesPrimaryPlugins,
              isKidsProfile: profile.isKidsProfile,
              maxRating: profile.maxRating,
              allowUnrated: profile.allowUnrated,
              ...(options.kidsRules && profile.kidsRules != null
                ? { kidsRules: toKidsRulesView(profile.kidsRules, profile.kidsRulesUpdatedAt) ?? undefined }
                : {}),
            },
          }
        : {}),
    },
    collections: Array.isArray(collectionsRow?.collections) ? collectionsRow.collections : [],
    lists: lists.map((list) => ({
      id: list.id,
      name: list.name,
      description: list.description ?? null,
      kind: list.kind,
      // How the list is sorted everywhere it is read (#1190).
      sortMode: list.sortMode,
      items: list.items.map((item) => ({
        type: item.type,
        imdbId: item.imdbId,
        addedAt: item.addedAt.toISOString(),
        position: item.position ?? null,
      })),
    })),
    watchEvents: watchEvents.map((event) => ({
      type: event.type,
      imdbId: event.imdbId,
      seriesImdbId: event.seriesImdbId,
      season: event.season,
      episode: event.episode,
      watchedAt: event.watchedAt.toISOString(),
      plays: event.plays,
      note: event.note,
    })),
    seriesProgress: seriesProgress.map((sp) => ({
      seriesImdbId: sp.seriesImdbId,
      lastSeason: sp.lastSeason,
      lastEpisode: sp.lastEpisode,
      lastWatchedAt: sp.lastWatchedAt.toISOString(),
    })),
    ratings,
    playback: playbackRows.map((row) => ({
      type: row.type,
      imdbId: row.imdbId,
      season: row.season,
      episode: row.episode,
      progress: row.progress,
      positionSeconds: row.positionSeconds,
      durationSeconds: row.durationSeconds,
      pausedAt: row.pausedAt.toISOString(),
    })),
    tags: tagRows.map((tag) => ({
      name: tag.name,
      createdAt: tag.createdAt.toISOString(),
      items: tag.items.map((item) => ({ type: item.type, imdbId: item.imdbId, createdAt: item.createdAt.toISOString() })),
    })),
    droppedShows: droppedRows.map((row) => ({
      imdbId: row.key.slice(droppedPrefix.length),
      droppedAt: row.updatedAt.toISOString(),
    })),
    tvSettings: isRecord(tvSettings) ? withoutTvCredentials(tvSettings) : null,
    homeLayout: homeRows.length > 0 ? { rows: homeRows } : null,
  };
  return payload;
};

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
      name: list.name.trim(),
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
      note: isString(event.note) ? event.note : null,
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
      note: isString(rating.note) ? rating.note : null,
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
      data: [{ profileId, kind: "tv-settings", document: tvSettings, version: 1, updatedAt }],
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

/**
 * The most profiles one account file may carry. Profiles aren't capped per
 * account, so this is far above any real household; it only stops a hand-made
 * file from making the review step read an unbounded number of entries.
 */
const MAX_ACCOUNT_FILE_PROFILES = 1000;

/**
 * The most entries one `POST /import/account` writes, each in a transaction of
 * its own. A larger file is reviewed whole and restored in batches of this
 * many (the website sends them one after another).
 */
const MAX_ACCOUNT_IMPORT_ENTRIES = 50;

const ACCOUNT_PROFILE_SELECT = { id: true, name: true, pinHash: true, isKidsProfile: true, accountId: true } as const;
type AccountProfile = {
  id: string;
  name: string;
  pinHash: string | null;
  isKidsProfile: boolean;
  accountId: string | null;
};

/**
 * The account the account export and import work on. `API_TOKEN` acts for
 * the admin's account, where `POST /profiles` puts the profiles it makes;
 * null only before any account exists, when every profile is the operator's.
 */
const accountOf = async (request: FastifyRequest): Promise<string | null> =>
  accountScope(request) ?? (await findAdminAccountId());

/** The account's profiles, oldest first. */
const findAccountProfiles = (accountId: string | null): Promise<AccountProfile[]> =>
  prisma.profile.findMany({
    where: accountId ? { accountId } : {},
    orderBy: { createdAt: "asc" },
    select: ACCOUNT_PROFILE_SELECT,
  });

const inAccount = (accountId: string | null, profile: { accountId: string | null }) =>
  !accountId || profile.accountId === accountId;

/** One profile's backup inside a file, as the account import reads it. */
type AccountEntry = { payload: unknown; name: string };

/**
 * An entry read and checked, once, by the preview and the import alike: the
 * kids flag the review shows is the one the created profile gets, and an
 * entry whose settings can't be read is refused rather than restored without
 * its limits.
 */
type ReadEntry =
  | { ok: true; entry: AccountEntry; prepared: PreparedImport; isKidsProfile: boolean }
  | { ok: false; entry: AccountEntry; refusal: ImportRefusal; isKidsProfile: false };

const entryOf = (payload: unknown): AccountEntry => {
  const profile = isRecord(payload) && isRecord(payload.profile) ? payload.profile : null;
  const name = profile && isString(profile.name) ? profile.name.trim() : "Imported profile";
  return { payload, name };
};

const readEntry = (entry: AccountEntry): ReadEntry => {
  const read = prepareProfileImport(entry.payload);
  if (!read.ok) return { ok: false, entry, refusal: read, isKidsProfile: false };
  const problem = read.prepared.settingsProblem;
  if (problem) {
    return {
      ok: false,
      entry,
      refusal: {
        ok: false,
        status: 400,
        body: { error: `This profile's settings can't be read: ${problem}`, code: "invalid_settings" },
      },
      isKidsProfile: false,
    };
  }
  return { ok: true, entry, prepared: read.prepared, isKidsProfile: read.prepared.settingsData.isKidsProfile === true };
};

/**
 * The entries of an account file, or of a single-profile file read as one
 * entry, so the account import takes either.
 */
const readAccountFile = (
  file: unknown
): ImportRefusal | { ok: true; kind: "account" | "profile"; entries: AccountEntry[]; skipped: string[] } => {
  if (isRecord(file) && file.kind === "account") {
    if (!Array.isArray(file.profiles)) {
      return { ok: false, status: 400, body: { error: "An account export lists its profiles under `profiles`" } };
    }
    if (file.profiles.length > MAX_ACCOUNT_FILE_PROFILES) {
      return {
        ok: false,
        status: 413,
        body: { error: `An account export can hold at most ${MAX_ACCOUNT_FILE_PROFILES} profiles`, code: "too_many_rows" },
      };
    }
    const skipped = Array.isArray(file.skipped)
      ? file.skipped.flatMap((entry: unknown) => (isRecord(entry) && isString(entry.name) ? [entry.name.trim()] : []))
      : [];
    return { ok: true, kind: "account", entries: file.profiles.map(entryOf), skipped };
  }
  if (isRecord(file) && IMPORTABLE_VERSIONS.includes(file.version)) {
    return { ok: true, kind: "profile", entries: [entryOf(file)], skipped: [] };
  }
  return {
    ok: false,
    status: 400,
    body: { error: `Expected an account export, or a profile export with version 1 or ${EXPORT_VERSION}` },
  };
};

/** Why an entry can't go into `target`, or null when it can. */
type TargetBlock = "kids_target" | "pin_locked";

const targetBlock = (
  request: FastifyRequest,
  entry: { isKidsProfile: boolean },
  target: Pick<AccountProfile, "id" | "pinHash" | "isKidsProfile">
): TargetBlock | null => {
  // A grown-up's lists and history don't belong in a kids profile.
  if (target.isKidsProfile && !entry.isKidsProfile) return "kids_target";
  if (!mayEditProfile(request, target)) return "pin_locked";
  return null;
};

const TARGET_BLOCK_MESSAGES: Record<TargetBlock, string> = {
  kids_target: "A kids profile can only receive data from a kids profile's export",
  pin_locked: "Enter this profile's PIN before importing into it",
};

const sameName = (a: string, b: string) => a.trim().toLocaleLowerCase() === b.trim().toLocaleLowerCase();

/**
 * Which profile each entry goes into by default: the one profile of the same
 * name, ignoring case. An entry two profiles could take (`Alex` and `alex`),
 * or whose one candidate another entry of the file also names, gets none and
 * is marked ambiguous, so the person picks rather than two libraries landing
 * in one profile.
 */
const matchEntries = (
  entries: AccountEntry[],
  profiles: AccountProfile[]
): { match: AccountProfile | null; ambiguous: boolean }[] => {
  const candidates = entries.map((entry) => profiles.filter((profile) => sameName(profile.name, entry.name)));
  const claims = new Map<string, number>();
  for (const found of candidates) {
    if (found.length === 1) claims.set(found[0]!.id, (claims.get(found[0]!.id) ?? 0) + 1);
  }
  return candidates.map((found) =>
    found.length === 1 && claims.get(found[0]!.id) === 1
      ? { match: found[0]!, ambiguous: false }
      : { match: null, ambiguous: found.length > 0 }
  );
};

/**
 * The account import's retry guard. The website names each entry it sends
 * with a key of its own making, kept across retries of the same review. The
 * key is claimed in the entry's transaction and, once the entry is written,
 * holds what it came to, so a retry (after a timeout the server outlived, say)
 * is answered with that outcome instead of creating the profile again. Kept a
 * day, which outlasts any review left open.
 */
const IMPORT_KEY_PATTERN = /^[A-Za-z0-9_-]{8,64}$/;
const IMPORT_KEY_PREFIX = "account-import:";
const IMPORT_KEY_RETENTION_MS = 24 * 60 * 60_000;

const importKeyOf = (accountId: string | null, key: string) => `${IMPORT_KEY_PREFIX}${accountId ?? "operator"}:${key}`;

type ImportedEntry = { profileId: string; profileName: string; created: boolean; summary: ImportSummary };

const readImportedEntry = (value: string | undefined): ImportedEntry | null => {
  if (!value) return null;
  try {
    const parsed: unknown = JSON.parse(value);
    if (
      isRecord(parsed) &&
      typeof parsed.profileId === "string" &&
      typeof parsed.profileName === "string" &&
      typeof parsed.created === "boolean" &&
      isRecord(parsed.summary)
    ) {
      return parsed as ImportedEntry;
    }
  } catch {
    // Not one of ours; treated as unknown below.
  }
  return null;
};

/** Thrown inside an entry's transaction to roll it back and report the entry as refused. */
class EntryRefused extends Error {
  constructor(readonly body: { error: string; code?: string }) {
    super(body.error);
  }
}

/** A file's kids rules as `parseProfileAttributes` reads them back, for `createProfileForRequest`. */
const kidsRulesBody = (write: KidsRulesWrite) => ({
  ...write.patch,
  ...(write.changedAt ? { updatedAt: write.changedAt.toISOString() } : {}),
});

const exportRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get("/export", async (request) => buildProfileExport(requireProfileId(request)));

  // Clears the active profile's watch history (with the progress worked out
  // from it and its resume points) or its ratings, short of deleting the
  // profile. Lists and settings are left alone.
  app.post<{ Body: unknown }>("/data/clear", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = (request.body ?? {}) as { history?: unknown; ratings?: unknown };
    const history = body.history === true;
    const ratings = body.ratings === true;
    if (!history && !ratings) return reply.code(400).send({ error: "Choose history, ratings or both" });

    const cleared = await prisma.$transaction(async (tx) => {
      const counts = { watchEvents: 0, seriesProgress: 0, playbackProgress: 0, ratings: 0 };
      if (history) {
        counts.watchEvents = (await tx.watchEvent.deleteMany({ where: { profileId } })).count;
        counts.seriesProgress = (await tx.seriesProgress.deleteMany({ where: { profileId } })).count;
        counts.playbackProgress = (await tx.playbackProgress.deleteMany({ where: { profileId } })).count;
        await tx.checkIn.deleteMany({ where: { profileId } });
      }
      if (ratings) counts.ratings = (await tx.rating.deleteMany({ where: { profileId } })).count;
      return counts;
    });
    return { cleared };
  });

  app.post<{ Body: unknown }>("/import", async (request, reply) => {
    const result = await importIntoProfile(request, requireProfileId(request), request.body);
    if (!result.ok) return reply.code(result.status).send(result.body);
    return reply.code(200).send({ status: "imported", summary: result.summary });
  });

  // Every profile of the account this request can open, one backup each. A
  // PIN profile whose PIN wasn't entered here is left out and named under
  // `skipped`, so the person knows the file isn't the whole account.
  app.get("/export/account", async (request) => {
    const accountId = await accountOf(request);
    const profiles = await findAccountProfiles(accountId);
    const payloads: ExportPayload[] = [];
    const skipped: { name: string }[] = [];
    // One at a time: each export is already ten queries at once. Each is read
    // in one repeatable-read transaction, its PIN checked first, so the
    // backup is of the profile as it was when that check passed: a PIN set
    // since the list above was read keeps the profile out.
    for (const listed of profiles) {
      const read = await prisma.$transaction(
        async (tx) => {
          const profile = await tx.profile.findUnique({ where: { id: listed.id }, select: ACCOUNT_PROFILE_SELECT });
          // Deleted, or moved out of the account, since the list was read.
          if (!profile || !inAccount(accountId, profile)) return null;
          if (!mayEditProfile(request, profile)) return { skipped: profile.name };
          return { payload: await buildProfileExport(profile.id, tx, { kidsRules: true }) };
        },
        {
          isolationLevel: Prisma.TransactionIsolationLevel.RepeatableRead,
          maxWait: IMPORT_TRANSACTION_MAX_WAIT_MS,
          timeout: IMPORT_TRANSACTION_TIMEOUT_MS,
        }
      );
      if (read && "payload" in read) payloads.push(read.payload);
      else if (read) skipped.push({ name: read.skipped });
    }
    return {
      kind: "account",
      version: EXPORT_VERSION,
      exportedAt: new Date().toISOString(),
      profiles: payloads,
      skipped,
    };
  });

  // The review step of the account import: which profile each entry of the
  // file would go into, matched by name, and which it can't. Writes nothing.
  app.post<{ Body: unknown }>("/import/account/preview", async (request, reply) => {
    const read = readAccountFile(request.body);
    if (!read.ok) return reply.code(read.status).send(read.body);

    const profiles = await findAccountProfiles(await accountOf(request));
    const canCreateProfiles = await hasParentalAuthority(request);
    const matches = matchEntries(read.entries, profiles);
    const entries = read.entries.map((raw, index) => {
      const entry = readEntry(raw);
      const { match, ambiguous } = matches[index]!;
      const blocked: TargetBlock | "unreadable" | "parental_authority" | "ambiguous" | null = !entry.ok
        ? "unreadable"
        : ambiguous
          ? "ambiguous"
          : match
            ? targetBlock(request, entry, match)
            : canCreateProfiles
              ? null
              : "parental_authority";
      return {
        index,
        name: raw.name,
        isKidsProfile: entry.isKidsProfile,
        // null: no profile of that name, so one will be created; or more
        // than one could take it ("ambiguous"), so the person picks.
        match: match ? { id: match.id, name: match.name } : null,
        blocked,
        ...(!entry.ok ? { error: entry.refusal.body.error } : {}),
      };
    });

    return {
      kind: read.kind,
      entries,
      skipped: read.skipped,
      canCreateProfiles,
      // The most entries one import request takes: a larger file goes in batches.
      maxEntriesPerImport: MAX_ACCOUNT_IMPORT_ENTRIES,
      // For picking another target: each with what would stop an entry going in.
      profiles: profiles.map((profile) => ({
        id: profile.id,
        name: profile.name,
        isKidsProfile: profile.isKidsProfile,
        locked: !mayEditProfile(request, profile),
      })),
    };
  });

  // Restores the entries the review step confirmed, at most
  // `MAX_ACCOUNT_IMPORT_ENTRIES` a request. Each is merged into the profile it
  // was mapped to (nothing there is deleted), or into a profile created for it
  // with the source's kids flag, parental limits and kids rules. Every entry
  // is checked before the first write; each is then written in a transaction
  // of its own, the new profile included, so one that fails leaves no
  // half-made profile and doesn't undo the others. An entry sent with an
  // `importKey` it was already imported under answers with that import.
  app.post<{ Body: unknown }>("/import/account", async (request, reply) => {
    const body = isRecord(request.body) ? request.body : null;
    const read = readAccountFile(body?.file);
    if (!read.ok) return reply.code(read.status).send(read.body);
    if (!Array.isArray(body?.mapping) || body.mapping.length === 0) {
      return reply.code(400).send({ error: "mapping must list at least one entry and its target" });
    }
    if (body.mapping.length > MAX_ACCOUNT_IMPORT_ENTRIES) {
      return reply.code(413).send({
        error: `Import at most ${MAX_ACCOUNT_IMPORT_ENTRIES} profiles at a time`,
        code: "too_many_entries",
      });
    }

    const accountId = await accountOf(request);
    const profiles = await findAccountProfiles(accountId);
    const seen = new Set<number>();
    const seenKeys = new Set<string>();
    type Planned = {
      entryIndex: number;
      name: string;
      entry: ReadEntry & { ok: true };
      target: AccountProfile | "new";
      importKey: string | null;
    };
    const plan: Planned[] = [];
    for (const raw of body.mapping as unknown[]) {
      const entryIndex = isRecord(raw) ? raw.entryIndex : undefined;
      const targetProfileId = isRecord(raw) ? raw.targetProfileId : undefined;
      const rawKey = isRecord(raw) ? raw.importKey : undefined;
      if (typeof entryIndex !== "number" || !Number.isInteger(entryIndex) || entryIndex < 0 || entryIndex >= read.entries.length) {
        return reply.code(400).send({ error: "Each mapping needs the entryIndex of an entry in the file" });
      }
      if (seen.has(entryIndex)) return reply.code(400).send({ error: "Each entry can be mapped once", entryIndex });
      seen.add(entryIndex);
      if (rawKey !== undefined && (typeof rawKey !== "string" || !IMPORT_KEY_PATTERN.test(rawKey) || seenKeys.has(rawKey))) {
        return reply
          .code(400)
          .send({ error: "importKey must be 8 to 64 letters, digits, - or _, and each entry's own", entryIndex });
      }
      if (typeof rawKey === "string") seenKeys.add(rawKey);
      const importKey = typeof rawKey === "string" ? importKeyOf(accountId, rawKey) : null;

      const entry = readEntry(read.entries[entryIndex]!);
      if (!entry.ok) return reply.code(entry.refusal.status).send({ ...entry.refusal.body, entryIndex });

      if (targetProfileId === "new") {
        plan.push({ entryIndex, name: entry.entry.name, entry, target: "new", importKey });
        continue;
      }
      const target = typeof targetProfileId === "string" ? profiles.find((profile) => profile.id === targetProfileId) : undefined;
      // Another account's profile answers as a missing one does.
      if (!target) return reply.code(404).send({ error: "Profile not found", entryIndex });
      const blocked = targetBlock(request, entry, target);
      if (blocked) {
        return reply
          .code(blocked === "pin_locked" ? 403 : 409)
          .send({ error: TARGET_BLOCK_MESSAGES[blocked], code: blocked, entryIndex });
      }
      plan.push({ entryIndex, name: entry.entry.name, entry, target, importKey });
    }
    if (plan.some((item) => item.target === "new") && !(await hasParentalAuthority(request))) {
      return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
    }

    // Keys from imports older than any review still open.
    if (plan.some((item) => item.importKey)) {
      await prisma.kV.deleteMany({
        where: { key: { startsWith: IMPORT_KEY_PREFIX }, updatedAt: { lt: new Date(Date.now() - IMPORT_KEY_RETENTION_MS) } },
      });
    }

    const results: unknown[] = [];
    let createdAny = false;
    for (const item of plan) {
      try {
        const outcome = await prisma.$transaction(
          async (tx): Promise<{ done: ImportedEntry; replayed: boolean }> => {
            if (item.importKey) {
              // A second request with the same key waits here until the
              // first's transaction ends, then finds what it wrote.
              const claimed = await tx.kV.createMany({
                data: [{ key: item.importKey, value: "", updatedAt: new Date() }],
                skipDuplicates: true,
              });
              if (claimed.count === 0) {
                // Locked until this entry commits, so two requests that both
                // find the key's profile gone don't both import it again.
                await tx.$executeRaw`SELECT key FROM "KV" WHERE key = ${item.importKey} FOR UPDATE`;
                const row = await tx.kV.findUnique({ where: { key: item.importKey } });
                const done = readImportedEntry(row?.value);
                if (!done) throw new Error("An account import key holds no outcome");
                const went = await tx.profile.findUnique({ where: { id: done.profileId }, select: { accountId: true } });
                if (went && inAccount(accountId, went)) return { done, replayed: true };
                // The profile it went into was deleted since: import it afresh
                // under the same key, which takes the new outcome below.
              }
            }

            let target: { id: string; name: string };
            if (item.target === "new") {
              // POST /profiles' rules, with the source's appearance, kids flag,
              // parental limits and kids rules; a PIN never travels in a backup.
              const { settingsData, kidsRules } = item.entry.prepared;
              const made = await createProfileForRequest(
                request,
                { ...settingsData, ...(kidsRules ? { kidsRules: kidsRulesBody(kidsRules) } : {}), name: item.name },
                tx
              );
              if (!made.ok) throw new EntryRefused(made.body);
              target = made.profile;
            } else {
              // Checked again on the row as it is now, locked until this entry
              // commits: an earlier entry's import may have taken long enough
              // for the profile to gain a PIN, turn kids or leave the account.
              await tx.$executeRaw`SELECT id FROM "Profile" WHERE id = ${item.target.id}::uuid FOR NO KEY UPDATE`;
              const current = await tx.profile.findUnique({ where: { id: item.target.id }, select: ACCOUNT_PROFILE_SELECT });
              if (!current || !inAccount(accountId, current)) {
                throw new EntryRefused({ error: "Profile not found", code: "profile_not_found" });
              }
              const blocked = targetBlock(request, item.entry, current);
              if (blocked) throw new EntryRefused({ error: TARGET_BLOCK_MESSAGES[blocked], code: blocked });
              target = current;
            }
            const written = await writeProfileImport(request, target.id, item.entry.prepared, tx, { restoreSettings: false });
            const done: ImportedEntry = {
              profileId: target.id,
              profileName: target.name,
              created: item.target === "new",
              summary: written.summary,
            };
            if (item.importKey) {
              await tx.kV.update({ where: { key: item.importKey }, data: { value: JSON.stringify(done) } });
            }
            return { done, replayed: false };
          },
          { maxWait: IMPORT_TRANSACTION_MAX_WAIT_MS, timeout: IMPORT_TRANSACTION_TIMEOUT_MS }
        );
        createdAny ||= outcome.done.created;
        results.push({
          entryIndex: item.entryIndex,
          name: item.name,
          status: "imported",
          ...outcome.done,
          ...(outcome.replayed ? { alreadyImported: true } : {}),
        });
      } catch (error) {
        if (error instanceof EntryRefused) {
          results.push({ entryIndex: item.entryIndex, name: item.name, status: "failed", ...error.body });
          continue;
        }
        request.log.error({ err: error, entryIndex: item.entryIndex }, "Account import entry failed and was rolled back");
        results.push({
          entryIndex: item.entryIndex,
          name: item.name,
          status: "failed",
          error: "This profile's import failed, so nothing from it was saved. Try again in a moment.",
          code: "import_failed",
        });
      }
    }

    // Only once committed, as for a single import.
    if (createdAny) invalidateProfileCache();

    return reply.code(200).send({ status: "imported", profiles: results });
  });

  app.post<{ Body: unknown }>("/import/csv", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body as { csv?: unknown } | null;
    if (!body || typeof body.csv !== "string" || !body.csv.trim()) {
      return reply.code(400).send({ error: "csv is required" });
    }

    const [headerRow, ...rest] = parseCsv(body.csv);
    if (!headerRow) {
      return reply.code(400).send({ error: "No rows found in CSV" });
    }
    const rows = [headerRow, ...rest];

    const header = headerRow.map((h) => h.trim().toLowerCase());
    const col = (name: string) => header.indexOf(name);
    const imdbIdCol = col("imdbid");
    const typeCol = col("type");
    const seasonCol = col("season");
    const episodeCol = col("episode");
    const watchedAtCol = col("watchedat");

    if (imdbIdCol === -1 || typeCol === -1 || watchedAtCol === -1) {
      return reply.code(400).send({
        error: "CSV header must include at least: imdbId,type,watchedAt (season,episode optional)",
      });
    }

    const dataRows = rows.slice(1);
    if (dataRows.length > MAX_IMPORT_ROWS) {
      return reply.code(413).send({ error: tooManyRowsMessage("CSV rows"), code: "too_many_rows" });
    }

    let imported = 0;
    let skipped = 0;
    const watchEventInputs: WatchEventInput[] = [];

    for (const row of dataRows) {
      if (row.length === 0 || row.every((cell) => cell.trim() === "")) continue;

      const imdbId = normalizeImdbId(row[imdbIdCol]);
      const rawType = row[typeCol]?.trim().toLowerCase();
      const watchedAt = parseDate(row[watchedAtCol]?.trim());

      if (!imdbId || (rawType !== "movie" && rawType !== "episode") || !watchedAt) {
        skipped += 1;
        continue;
      }

      const rawSeason = seasonCol !== -1 ? row[seasonCol]?.trim() : "";
      const rawEpisode = episodeCol !== -1 ? row[episodeCol]?.trim() : "";
      const season = rawSeason ? boundedInt(rawSeason, 0, MAX_SEASON) : null;
      const episode = rawEpisode ? boundedInt(rawEpisode, 0, MAX_EPISODE) : null;
      if ((rawSeason && season === null) || (rawEpisode && episode === null)) {
        skipped += 1;
        continue;
      }

      const type = rawType as WatchEventType;
      const seriesImdbId = type === "episode" ? imdbId : null;

      watchEventInputs.push({ type, imdbId, seriesImdbId, season, episode, watchedAt });
      imported += 1;
    }

    await batchUpsertWatchEvents(profileId, watchEventInputs, request.log);

    return reply.code(200).send({ status: "imported", summary: { imported, skipped } });
  });
};

export function parseCsv(input: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [];
  let field = "";
  let inQuotes = false;

  for (let i = 0; i < input.length; i++) {
    const ch = input[i];

    if (inQuotes) {
      if (ch === '"') {
        if (input[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += ch;
      }
      continue;
    }

    if (ch === '"') {
      inQuotes = true;
    } else if (ch === ",") {
      row.push(field);
      field = "";
    } else if (ch === "\n" || ch === "\r") {
      if (ch === "\r" && input[i + 1] === "\n") i++;
      row.push(field);
      rows.push(row);
      row = [];
      field = "";
    } else {
      field += ch;
    }
  }

  if (field.length > 0 || row.length > 0) {
    row.push(field);
    rows.push(row);
  }

  return rows.filter((r) => r.length > 0);
}

export default exportRoutes;
