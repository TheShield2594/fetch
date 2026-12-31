/** The backup file's format (#1436): its version, the shapes it holds, and helpers both directions share. */

import { ItemType, ListItemType, ListKind, Prisma, WatchEventType } from "@prisma/client";
import { prisma } from "../prisma.js";
import { getProfileCollections, sealCollections } from "../profile-collections.js";
import { type ProfileAttributeUpdate } from "../profile-view.js";
import { type KidsRulesView } from "../kids-rules.js";
import { type CollectionJson, validateCollections } from "../collections.js";
import { isRecord } from "../import-validation.js";
import { normalizeContentId } from "../content-id.js";
import { type StoredRow } from "../home-layout.js";

// A backup restores every title it holds, including those known by a prefixed
// id rather than an IMDb one (lib/content-id.ts), so the ids it accepts are the
// ones the rest of the API keys titles by.
export const normalizeImdbId = normalizeContentId;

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
export const EXPORT_VERSION = 2;
export const IMPORTABLE_VERSIONS: readonly unknown[] = [1, 2];

/**
 * Long enough for a file at every row cap to land, short of holding a
 * connection forever. Each statement still has `DATABASE_STATEMENT_TIMEOUT_MS`.
 */
export const IMPORT_TRANSACTION_TIMEOUT_MS = 10 * 60_000;
export const IMPORT_TRANSACTION_MAX_WAIT_MS = 10_000;

/** The caps PATCH /lists/:id and POST /tags put on what a person types. */
export const MAX_LIST_NAME = 100;
export const MAX_LIST_DESCRIPTION = 280;
export const MAX_TAG_NAME = 50;
/** The largest position the 32-bit column holds. */
export const MAX_LIST_POSITION = 2_147_483_647;
/** A tagged title's id is free text on POST /tags/assign; this is only a sanity bound. */
export const MAX_TAGGED_ID = 300;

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

export interface ExportRating {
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

export interface ExportPayload {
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
  /** The TV's settings document as stored, less any credential or address; null when it has none. */
  tvSettings?: Record<string, unknown> | null | undefined;
  /** The Home rows someone arranged, as stored; null when nobody has. */
  homeLayout?: { rows: StoredRow[] } | null | undefined;
  /** Parts left out because the server's encryption key changed since they were saved. */
  unreadable?: ("tvSettings" | "collections")[] | undefined;
}

export const isString = (v: unknown): v is string => typeof v === "string" && v.trim().length > 0;

export const parseDate = (v: unknown): Date | null => {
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
export const importCollections = async (
  profileId: string,
  raw: unknown,
  restoredListIds: Map<string, string>,
  client: Prisma.TransactionClient = prisma
): Promise<number> => {
  if (!Array.isArray(raw) || raw.length === 0) return 0;
  const remapped = raw.map((collection) => remapListSources(collection, restoredListIds));
  const incoming = validateCollections(remapped);
  if (!incoming.ok) return 0;

  const current = await getProfileCollections(profileId, client);
  const existing = Array.isArray(current?.collections) ? (current.collections as unknown as CollectionJson[]) : [];
  const existingIds = new Set(existing.map((collection) => collection.id));
  const added = incoming.value.filter((collection) => !existingIds.has(collection.id));
  if (added.length === 0) return 0;

  const merged = [...existing, ...added];
  const checked = validateCollections(merged);
  if (!checked.ok) return 0;
  const collections = sealCollections(checked.value);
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

/**
 * Folder rows without their sources' addon addresses, for a backup file: one
 * can hold the addon's key. A TV finds the addon among the installed ones by
 * the id beside it, so a restored folder works once the addon is back.
 */
export const withoutSourceAddresses = (collections: unknown[]): unknown[] =>
  collections.map((collection) => {
    if (!isRecord(collection) || !Array.isArray(collection.folders)) return collection;
    const strip = (sources: unknown) =>
      Array.isArray(sources)
        ? (sources as unknown[]).map((source) => {
            if (!isRecord(source) || !("addonUrl" in source)) return source;
            return Object.fromEntries(Object.entries(source).filter(([key]) => key !== "addonUrl"));
          })
        : sources;
    return {
      ...collection,
      folders: collection.folders.map((folder: unknown) =>
        isRecord(folder)
          ? {
              ...folder,
              ...("sources" in folder ? { sources: strip(folder.sources) } : {}),
              ...("catalogSources" in folder ? { catalogSources: strip(folder.catalogSources) } : {}),
            }
          : folder
      ),
    };
  });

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
