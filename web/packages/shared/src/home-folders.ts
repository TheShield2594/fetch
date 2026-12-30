/**
 * Home folders moving between places: a file or a link coming in, and a
 * profile's folder rows going out to someone else.
 *
 * Home folders are stored the way the TV serializes them (`CollectionsDataStore`
 * on the TV, `lib/collections.ts` on the API): an array of folder rows ("collections"),
 * each with folders filled from sources. Three things write that shape:
 *
 * - the TV's own Export (Settings → Customise Home → Edit folders), a bare array;
 * - the website, as `{ collections: [...] }` in its full data export;
 * - Nuvio's collections export, which Fetch's format started from: the same array, with
 *   a field or two Fetch doesn't read (`focusGlowEnabled`), kept as they are.
 *
 * `readHomeFolders` takes any of them, mends what a TV would read anyway (a missing
 * provider, a lowercase tile shape, the older `catalogSources`), and drops what it
 * couldn't read, saying what it dropped, rather than refusing the whole file for
 * one bad source. `prepareHomeFoldersForSharing` is the other way: it leaves out
 * what only makes sense on the sharer's account (their own lists) and what may be
 * a secret (an addon's address, which often carries a debrid or account key).
 *
 * Both the website and the API use these, so a file checked in the browser and a
 * share checked by the server agree.
 */

/** As the API allows (`lib/collections.ts`). */
export const HOME_FOLDER_LIMITS = { rows: 50, foldersPerRow: 50, sourcesPerFolder: 30, text: 300 } as const;

type Json = Record<string, unknown>;
export type HomeFolderSourceJson = Json & { provider: string };
export type HomeFolderJson = Json & { id: string; title: string; sources: HomeFolderSourceJson[] };
export type HomeFolderRowJson = Json & { id: string; title: string; folders: HomeFolderJson[] };

const TMDB_SOURCE_TYPES = ["LIST", "COLLECTION", "COMPANY", "NETWORK", "DISCOVER", "PERSON", "DIRECTOR"];
const VIEW_MODES = ["TABBED_GRID", "ROWS", "FOLLOW_LAYOUT"];
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const isRecord = (value: unknown): value is Json => typeof value === "object" && value !== null && !Array.isArray(value);
const text = (value: unknown): string | null =>
  typeof value === "string" && value.trim() !== "" ? value.trim().slice(0, HOME_FOLDER_LIMITS.text) : null;
const positiveInt = (value: unknown): number | null => {
  const n = typeof value === "string" && /^\d+$/.test(value.trim()) ? Number(value.trim()) : value;
  return typeof n === "number" && Number.isInteger(n) && n > 0 ? n : null;
};

const newId = (): string => {
  const c = (globalThis as { crypto?: { randomUUID?: () => string } }).crypto;
  if (c?.randomUUID) return c.randomUUID();
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
};

/** The TV accepts these spellings of a tile shape (`validateCollectionsJson`). */
const tileShapeOf = (value: unknown): "POSTER" | "LANDSCAPE" | "SQUARE" | undefined => {
  const raw = typeof value === "string" ? value.trim().toUpperCase() : "";
  if (raw === "POSTER") return "POSTER";
  if (raw === "LANDSCAPE" || raw === "WIDE") return "LANDSCAPE";
  if (raw === "SQUARE") return "SQUARE";
  return undefined;
};

/** A source as the TV would read it, or null when the TV would skip it. */
function readSource(raw: unknown): HomeFolderSourceJson | null {
  if (!isRecord(raw)) return null;
  // The TV reads a source with no provider as an addon catalog.
  const provider = typeof raw.provider === "string" ? raw.provider.trim().toLowerCase() : "addon";
  const source: Json = { ...raw, provider };
  switch (provider) {
    case "addon": {
      const addonId = text(raw.addonId);
      const type = text(raw.type);
      const catalogId = text(raw.catalogId);
      if (!addonId || !type || !catalogId) return null;
      Object.assign(source, { addonId, type, catalogId });
      if (raw.addonUrl !== undefined && raw.addonUrl !== null) {
        if (typeof raw.addonUrl === "string" && raw.addonUrl.length <= 2048 && /^https?:\/\/\S+$/i.test(raw.addonUrl)) {
          source.addonUrl = raw.addonUrl;
        } else {
          delete source.addonUrl;
        }
      }
      return source as HomeFolderSourceJson;
    }
    case "tmdb": {
      const sourceType = typeof raw.tmdbSourceType === "string" ? raw.tmdbSourceType.trim().toUpperCase() : "";
      if (!TMDB_SOURCE_TYPES.includes(sourceType)) return null;
      source.tmdbSourceType = sourceType;
      if (sourceType !== "DISCOVER") {
        const tmdbId = positiveInt(raw.tmdbId);
        if (!tmdbId) return null;
        source.tmdbId = tmdbId;
      }
      if (raw.filters !== undefined && raw.filters !== null && !isRecord(raw.filters)) delete source.filters;
      if (typeof raw.mediaType === "string") {
        const media = raw.mediaType.trim().toUpperCase();
        if (media === "MOVIE" || media === "TV") source.mediaType = media;
        else delete source.mediaType;
      }
      return source as HomeFolderSourceJson;
    }
    case "trakt": {
      const traktListId = positiveInt(raw.traktListId);
      if (!traktListId) return null;
      source.traktListId = traktListId;
      return source as HomeFolderSourceJson;
    }
    case "fetch":
      return typeof raw.listId === "string" && UUID_PATTERN.test(raw.listId) ? (source as HomeFolderSourceJson) : null;
    case "local":
      return text(raw.listId) ? (source as HomeFolderSourceJson) : null;
    default:
      return null;
  }
}

/** Where a file's folder rows are: a bare array, or the website's and a share's wrappers. */
function rowsIn(raw: unknown): unknown[] | null {
  if (Array.isArray(raw)) return raw;
  if (!isRecord(raw)) return null;
  for (const key of ["collections", "homeFolders"] as const) {
    if (Array.isArray(raw[key])) return raw[key] as unknown[];
  }
  return null;
}

export type HomeFoldersReadNotes = {
  /** Sources a TV couldn't read: a TMDB source with no id, an unknown provider. */
  skippedSources: number;
  /** Rows, folders and sources past the limits. */
  overLimit: number;
  /** `fetch` sources naming a list this account doesn't have (see `knownListIds`). */
  foreignListSources: number;
};

export type HomeFoldersRead =
  | { ok: true; rows: HomeFolderRowJson[]; notes: HomeFoldersReadNotes }
  | { ok: false; error: string };

/**
 * The folder rows in an imported document: the parsed JSON of a file, a paste or
 * a link. `knownListIds`, when given, are the website lists of the account
 * importing: a `fetch` source naming any other list is someone else's and is
 * dropped (it would only ever be empty).
 */
export function readHomeFolders(raw: unknown, { knownListIds }: { knownListIds?: ReadonlySet<string> } = {}): HomeFoldersRead {
  const input = rowsIn(raw);
  if (!input) {
    return { ok: false, error: "That isn't a Home folders file. It should be what the TV, Nuvio or this website exported." };
  }
  const notes: HomeFoldersReadNotes = { skippedSources: 0, overLimit: 0, foreignListSources: 0 };
  const rows: HomeFolderRowJson[] = [];
  const rowIds = new Set<string>();
  for (const rawRow of input) {
    if (!isRecord(rawRow)) continue;
    if (rows.length >= HOME_FOLDER_LIMITS.rows) {
      notes.overLimit += 1;
      continue;
    }
    const folders: HomeFolderJson[] = [];
    const folderIds = new Set<string>();
    const rawFolders = Array.isArray(rawRow.folders) ? rawRow.folders : [];
    for (const rawFolder of rawFolders) {
      if (!isRecord(rawFolder)) continue;
      if (folders.length >= HOME_FOLDER_LIMITS.foldersPerRow) {
        notes.overLimit += 1;
        continue;
      }
      // `catalogSources` is the TV's older, addon-only form, read when `sources` is absent.
      const rawSources = Array.isArray(rawFolder.sources)
        ? rawFolder.sources
        : Array.isArray(rawFolder.catalogSources)
          ? rawFolder.catalogSources.map((s) => (isRecord(s) ? { ...s, provider: "addon" } : s))
          : [];
      const sources: HomeFolderSourceJson[] = [];
      for (const rawSource of rawSources) {
        const source = readSource(rawSource);
        if (!source) {
          notes.skippedSources += 1;
          continue;
        }
        if (source.provider === "fetch" && knownListIds && !knownListIds.has(source.listId as string)) {
          notes.foreignListSources += 1;
          continue;
        }
        if (sources.length >= HOME_FOLDER_LIMITS.sourcesPerFolder) {
          notes.overLimit += 1;
          continue;
        }
        sources.push(source);
      }
      let id = text(rawFolder.id);
      if (!id || folderIds.has(id)) id = newId();
      folderIds.add(id);
      const folder: Json = { ...rawFolder, id, title: text(rawFolder.title) ?? "Folder", sources };
      delete folder.catalogSources;
      const shape = tileShapeOf(rawFolder.tileShape);
      if (shape) folder.tileShape = shape;
      else delete folder.tileShape;
      folders.push(folder as HomeFolderJson);
    }
    let id = text(rawRow.id);
    if (!id || rowIds.has(id)) id = newId();
    rowIds.add(id);
    const row: Json = { ...rawRow, id, title: text(rawRow.title) ?? "Imported row", folders };
    if (!VIEW_MODES.includes(row.viewMode as string)) delete row.viewMode;
    rows.push(row as HomeFolderRowJson);
  }
  if (rows.length === 0) return { ok: false, error: "There are no folder rows in that file." };
  return { ok: true, rows, notes };
}

/** `readHomeFolders` for text: a file's contents or a paste. */
export function readHomeFoldersText(json: string, options?: { knownListIds?: ReadonlySet<string> }): HomeFoldersRead {
  let parsed: unknown;
  try {
    parsed = JSON.parse(json.replace(/^\uFEFF/, ""));
  } catch {
    return { ok: false, error: "That isn't valid JSON. Paste the whole file, from the first [ or { to the last ] or }." };
  }
  return readHomeFolders(parsed, options);
}

/**
 * Whether an addon's address looks like it carries settings or a key: a query,
 * or a path segment with an `=`, or a long run of letters and digits, the way
 * configured addons put them (`/realdebrid=abc…/`, `/eyJ…/`).
 */
export function addonUrlLooksPersonal(url: string): boolean {
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return true;
  }
  if (parsed.search || parsed.username || parsed.password) return true;
  return parsed.pathname
    .split("/")
    .filter((segment) => segment && segment.toLowerCase() !== "manifest.json")
    .some((segment) => segment.includes("=") || segment.includes("%") || /[A-Za-z0-9_-]{24,}/.test(segment));
}

const UUID = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";

/**
 * The address of Fetch's own addon for one profile: that profile's lists and
 * watch history, on whichever install, so never something to share. In each of
 * its forms: the API's `/addon/stremio/<key>`, and the addon service's
 * `/u/<profile>/<key>` and `/p/<profile>`; as the manifest's address or the
 * base a TV keeps.
 */
const FETCH_PROFILE_ADDON = new RegExp(`/(?:addon/stremio/[^/]+|u/${UUID}/[^/]+|p/${UUID})(?:/manifest\\.json)?/*$`, "i");

export function isFetchProfileAddonUrl(url: string): boolean {
  try {
    return FETCH_PROFILE_ADDON.test(new URL(url).pathname);
  } catch {
    return false;
  }
}

export type HomeFoldersShareNotes = {
  /** Sources from the sharer's own lists, which nobody else can read. */
  removedListSources: number;
  /** Addon addresses left out (`keepAddonUrls` off). */
  removedAddonUrls: number;
  /** Folders and rows with nothing left to fill them, left out. */
  removedEmpty: number;
};

/**
 * Folder rows ready for someone else: without the sharer's own website and TV
 * lists, which would only be empty for them, and without addon addresses unless
 * `keepAddonUrls` (they often carry a key; the sharer's own Fetch addon's is left
 * out even then). A folder only those lists filled,
 * and a row left with no folders, are left out too.
 */
export function prepareHomeFoldersForSharing(
  rows: readonly Json[],
  { keepAddonUrls = false }: { keepAddonUrls?: boolean } = {}
): { rows: HomeFolderRowJson[]; notes: HomeFoldersShareNotes } {
  const notes: HomeFoldersShareNotes = { removedListSources: 0, removedAddonUrls: 0, removedEmpty: 0 };
  const read = readHomeFolders(rows);
  if (!read.ok) return { rows: [], notes };
  const out: HomeFolderRowJson[] = [];
  for (const row of read.rows) {
    const folders: HomeFolderJson[] = [];
    for (const folder of row.folders) {
      const sources: HomeFolderSourceJson[] = [];
      for (const source of folder.sources) {
        if (source.provider === "fetch" || source.provider === "local") {
          notes.removedListSources += 1;
          continue;
        }
        if (source.provider === "addon" && typeof source.addonUrl === "string" && (!keepAddonUrls || isFetchProfileAddonUrl(source.addonUrl))) {
          const rest: Json = { ...source };
          delete rest.addonUrl;
          notes.removedAddonUrls += 1;
          sources.push(rest as HomeFolderSourceJson);
          continue;
        }
        sources.push(source);
      }
      if (sources.length === 0 && folder.sources.length > 0) {
        notes.removedEmpty += 1;
        continue;
      }
      folders.push({ ...folder, sources });
    }
    if (folders.length === 0) {
      notes.removedEmpty += 1;
      continue;
    }
    out.push({ ...row, folders });
  }
  return { rows: out, notes };
}

export type HomeFoldersMergeMode = "add" | "replace";

/**
 * Imported rows put together with the profile's own. `replace` keeps only the
 * imported ones. `add` puts each imported row where the same row already is
 * (by id: importing a file twice updates it rather than doubling it) and the
 * rest after the profile's own.
 */
export function mergeImportedHomeFolders<T extends { id: string }>(current: readonly T[], imported: readonly T[], mode: HomeFoldersMergeMode): T[] {
  if (mode === "replace") return [...imported];
  const byId = new Map(imported.map((row) => [row.id, row]));
  const merged = current.map((row) => byId.get(row.id) ?? row);
  const present = new Set(current.map((row) => row.id));
  return [...merged, ...imported.filter((row) => !present.has(row.id))].slice(0, HOME_FOLDER_LIMITS.rows);
}
