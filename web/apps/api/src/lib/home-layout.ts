import { prisma } from "./prisma.js";
import { readCachedManifest } from "./addon-manifest.js";
import { peekProfileCollections } from "./profile-collections.js";
import { getProfileDocument, writeProfileDocument } from "./profile-document.js";

/**
 * The order and visibility of a profile's Home rows on the TV.
 *
 * A row is named by a key that says where it comes from:
 *
 *   - `addon:<addonId>:<type>:<catalogId>` — an addon catalog. `addonId` is the
 *     manifest's own id, the same one the TV's `SyncCatalogItem.addon_id` holds,
 *     and each part is URI-encoded so a `:` inside one can't split it.
 *   - `list:<uuid>` — one of the website's lists (watchlist, collection or a
 *     custom list), so a list made here can sit on Home like any catalog.
 *   - `collection:<id>` — one of the profile's collections (`/collections`),
 *     the TV's custom Home rows, by the id the TV gave it.
 *   - `builtin:<name>` — a row the TV draws itself, such as Continue Watching
 *     or Live now ([BUILTIN_ROWS]).
 *
 * Any other prefix is a row this server doesn't know how to resolve. Those are
 * kept exactly as sent: the TV owns them.
 *
 * What is stored is only what someone arranged. Reading the layout merges in
 * every row the profile's addons and lists provide that isn't placed yet (at
 * the end, visible) and drops rows whose addon or list is gone, so removing an
 * addon takes its rows with it without disturbing the rest of the order.
 *
 * The TV's own rows (Live now, Watchlist, New episodes; #1683) were each TV's to
 * place before they were listed here. Until one is really arranged it isn't
 * stored, and it is given as `placed: false` near the top, where a TV starts
 * with it. A TV takes such a row to mean "not decided", keeps its own place for
 * it, and sends that up. [dropUndecidedRows] keeps a client that only sends
 * every row back from deciding it by accident.
 */

export const MAX_HOME_ROWS = 500;
export const MAX_ROW_KEY_LENGTH = 600;

const CONTINUE_WATCHING_KEY = "builtin:continue_watching";

/** `about` tells the Home layout assistant what the row holds. `tvOwned` rows are described above. */
export const BUILTIN_ROWS: readonly { key: string; title: string; about: string; tvOwned?: true }[] = [
  { key: CONTINUE_WATCHING_KEY, title: "Continue Watching", about: "films and episodes that were started" },
  {
    key: "builtin:live_now",
    title: "Live now",
    about: "sports being played now on the profile's Live TV channels; only on screen while a game is on",
    tvOwned: true,
  },
  { key: "builtin:watchlist", title: "Watchlist", about: "the profile's watchlist, most recently added first", tvOwned: true },
  {
    key: "builtin:new_episodes",
    title: "New episodes",
    about: "unwatched episodes of followed shows from the last 7 days",
    tvOwned: true,
  },
];

const TV_OWNED_KEYS: ReadonlySet<string> = new Set(BUILTIN_ROWS.filter((row) => row.tvOwned).map((row) => row.key));

export const builtinRowAbout = (key: string): string | undefined => BUILTIN_ROWS.find((row) => row.key === key)?.about;

export type StoredRow = { key: string; hidden: boolean; title?: string };

export type HomeRowSource = "addon" | "list" | "collection" | "builtin" | "other";

export type HomeRow = {
  key: string;
  /** The name shown: one given on the website or a device, else `defaultTitle`. */
  title: string;
  /**
   * The name the row's catalog, list or folder gives it; `title` differs when
   * the row was renamed. Null when this server can't resolve the row, so it
   * can't tell a rename from the stored name.
   */
  defaultTitle: string | null;
  hidden: boolean;
  source: HomeRowSource;
  /** The addon's name, for addon rows. */
  addonName: string | null;
  /** The catalog's content type (movie, series…), for addon rows. */
  type: string | null;
  /**
   * False for a row this server can't currently resolve: its addon's manifest
   * couldn't be read, or the catalog is no longer in it. Kept, by name.
   */
  available: boolean;
  /** Only on a row nobody has arranged yet, which is listed where it would go by default. */
  placed?: false;
};

const enc = encodeURIComponent;

export const addonRowKey = (addonId: string, type: string, catalogId: string): string =>
  `addon:${enc(addonId)}:${enc(type)}:${enc(catalogId)}`;

export const listRowKey = (listId: string): string => `list:${listId}`;

export const collectionRowKey = (collectionId: string): string => `collection:${enc(collectionId)}`;

type ParsedKey =
  | { source: "addon"; addonId: string; type: string; catalogId: string }
  | { source: "list"; listId: string }
  | { source: "collection"; collectionId: string }
  | { source: "builtin"; name: string }
  | { source: "other" };

const decode = (part: string): string | null => {
  try {
    return decodeURIComponent(part);
  } catch {
    return null;
  }
};

export const parseRowKey = (key: string): ParsedKey => {
  const [prefix, ...parts] = key.split(":");
  if (prefix === "addon" && parts.length === 3) {
    const [addonId, type, catalogId] = parts.map(decode);
    if (addonId && type && catalogId) return { source: "addon", addonId, type, catalogId };
  }
  if (prefix === "list" && parts.length === 1 && parts[0]) return { source: "list", listId: parts[0] };
  if (prefix === "collection" && parts.length === 1 && parts[0]) {
    const collectionId = decode(parts[0]);
    if (collectionId) return { source: "collection", collectionId };
  }
  if (prefix === "builtin" && parts.length === 1 && parts[0]) return { source: "builtin", name: parts[0] };
  return { source: "other" };
};

/** A row key has to name a source, `prefix:rest`, with nothing exotic in it. */
export const isValidRowKey = (key: string): boolean =>
  key.length <= MAX_ROW_KEY_LENGTH && /^[a-z_]+:[^\s]+$/.test(key);

/** Reads a stored document's rows, skipping anything that isn't one. */
export const readStoredRows = (document: unknown): StoredRow[] => {
  const rows = (document as { rows?: unknown } | null)?.rows;
  if (!Array.isArray(rows)) return [];
  return rows.flatMap((entry): StoredRow[] => {
    const row = entry as { key?: unknown; hidden?: unknown; title?: unknown } | null;
    if (typeof row?.key !== "string" || !isValidRowKey(row.key)) return [];
    return [
      {
        key: row.key,
        hidden: row.hidden === true,
        ...(typeof row.title === "string" && row.title.trim() ? { title: row.title.trim().slice(0, 300) } : {}),
      },
    ];
  });
};

type SourceRow = Omit<HomeRow, "hidden" | "defaultTitle" | "placed">;

/** What a profile's addons and lists can put on Home, plus what decides pruning. */
export type HomeRowContext = {
  sources: SourceRow[];
  installedAddonIds: Set<string>;
  /** An installed addon whose manifest was never read: its rows can't be ruled out. */
  hasUnidentifiedAddon: boolean;
  listIds: Set<string>;
  /** Null when the profile has never had collections stored: then none can be ruled out. */
  collectionIds: Set<string> | null;
  /** The folder titles in each folder row, by its row key, for the Home layout assistant. */
  folderTitles?: Map<string, string[]>;
};

export const loadHomeRowContext = async (profileId: string): Promise<HomeRowContext> => {
  const [addons, lists, collectionsRow] = await Promise.all([
    prisma.profileAddon.findMany({
      where: { profileId },
      orderBy: [{ position: "asc" }, { createdAt: "asc" }],
      select: { addonId: true, name: true, manifest: true },
    }),
    prisma.list.findMany({
      where: { profileId },
      orderBy: { createdAt: "asc" },
      select: { id: true, name: true, kind: true },
    }),
    peekProfileCollections(profileId),
  ]);

  const sources: SourceRow[] = BUILTIN_ROWS.map((row) => ({
    key: row.key,
    title: row.title,
    source: "builtin",
    addonName: null,
    type: null,
    available: true,
  }));

  const installedAddonIds = new Set<string>();
  let hasUnidentifiedAddon = false;
  for (const addon of addons) {
    if (!addon.addonId) {
      hasUnidentifiedAddon = true;
      continue;
    }
    installedAddonIds.add(addon.addonId);
    for (const catalog of readCachedManifest(addon.manifest)?.catalogs ?? []) {
      sources.push({
        key: addonRowKey(addon.addonId, catalog.type, catalog.id),
        title: catalog.name,
        source: "addon",
        addonName: addon.name,
        type: catalog.type,
        available: true,
      });
    }
  }

  // The watchlist and the collection first, as the rest of the website orders them.
  const kindRank = { watchlist: 0, collection: 1, custom: 2, smart: 2 } as const;
  for (const list of [...lists].sort((a, b) => kindRank[a.kind] - kindRank[b.kind])) {
    sources.push({ key: listRowKey(list.id), title: list.name, source: "list", addonName: null, type: null, available: true });
  }

  const collections = readCollections(collectionsRow?.collections);
  for (const collection of collections) {
    sources.push({
      key: collectionRowKey(collection.id),
      title: collection.title,
      source: "collection",
      addonName: null,
      type: null,
      available: true,
    });
  }

  return {
    sources,
    installedAddonIds,
    hasUnidentifiedAddon,
    listIds: new Set(lists.map((list) => list.id)),
    collectionIds: collectionsRow ? new Set(collections.map((collection) => collection.id)) : null,
    folderTitles: new Map(collections.map((collection) => [collectionRowKey(collection.id), collection.folders])),
  };
};

/** The id, title and folder titles of each stored collection, skipping anything malformed. */
const readCollections = (value: unknown): { id: string; title: string; folders: string[] }[] =>
  Array.isArray(value)
    ? value.flatMap((entry) => {
        const collection = entry as { id?: unknown; title?: unknown; folders?: unknown } | null;
        if (typeof collection?.id !== "string" || !collection.id) return [];
        const folders = Array.isArray(collection.folders)
          ? collection.folders.flatMap((folder: unknown) => {
              const title = (folder as { title?: unknown } | null)?.title;
              return typeof title === "string" && title.trim() ? [title.trim()] : [];
            })
          : [];
        return [{ id: collection.id, title: typeof collection.title === "string" && collection.title ? collection.title : "Collection", folders }];
      })
    : [];

/** Whether a stored row's source still exists for this profile. */
const rowStillBelongs = (row: StoredRow, context: HomeRowContext): boolean => {
  const parsed = parseRowKey(row.key);
  switch (parsed.source) {
    case "addon":
      return context.installedAddonIds.has(parsed.addonId) || context.hasUnidentifiedAddon;
    case "list":
      return context.listIds.has(parsed.listId);
    case "collection":
      return context.collectionIds === null || context.collectionIds.has(parsed.collectionId);
    default:
      return true;
  }
};

/** Stored rows minus those whose addon or list was removed, first occurrence of each key only. */
export const pruneRows = (rows: StoredRow[], context: HomeRowContext): StoredRow[] => {
  const seen = new Set<string>();
  return rows.filter((row) => {
    if (seen.has(row.key) || !rowStillBelongs(row, context)) return false;
    seen.add(row.key);
    return true;
  });
};

/**
 * The full ordered layout: what was arranged, then everything not yet placed,
 * except the TV's own rows, which start at the top, under Continue Watching.
 */
export const mergeHomeLayout = (stored: StoredRow[], context: HomeRowContext): HomeRow[] => {
  const sourcesByKey = new Map(context.sources.map((row) => [row.key, row]));
  const placed = pruneRows(stored, context).map((row): HomeRow => {
    const source = sourcesByKey.get(row.key);
    if (source) return { ...source, hidden: row.hidden, title: row.title ?? source.title, defaultTitle: source.title };
    const parsed = parseRowKey(row.key);
    return {
      key: row.key,
      title: row.title ?? (parsed.source === "addon" ? parsed.catalogId : row.key),
      defaultTitle: null,
      hidden: row.hidden,
      source: parsed.source,
      addonName: null,
      type: parsed.source === "addon" ? parsed.type : null,
      // An `other` row is the TV's to resolve, not missing; so is a collection
      // when the profile has none stored here yet.
      available: parsed.source === "other" || (parsed.source === "collection" && context.collectionIds === null),
    };
  });
  const placedKeys = new Set(placed.map((row) => row.key));
  const unplaced = context.sources
    .filter((row) => !placedKeys.has(row.key))
    .map((row): HomeRow => ({ ...row, hidden: false, defaultTitle: row.title, placed: false }));
  const tvOwned = unplaced.filter((row) => TV_OWNED_KEYS.has(row.key));
  const rows = [...placed, ...unplaced.filter((row) => !TV_OWNED_KEYS.has(row.key))];
  rows.splice(rows[0]?.key === CONTINUE_WATCHING_KEY ? 1 : 0, 0, ...tvOwned);
  return rows;
};

/**
 * [rows] about to be saved, without the TV's own rows that nobody has decided on:
 * not in [stored], shown, and sent just where [mergeHomeLayout] puts them by
 * itself. Leaving one out changes nothing about how the layout reads, but a TV
 * that has its own place for the row still gets to keep it.
 */
export const dropUndecidedRows = (rows: StoredRow[], stored: StoredRow[], context: HomeRowContext): StoredRow[] => {
  const decided = new Set(stored.map((row) => row.key));
  const reading = (candidate: StoredRow[]) => JSON.stringify(mergeHomeLayout(candidate, context).map((row) => [row.key, row.hidden]));
  const wanted = reading(rows);
  return rows
    .filter((row) => TV_OWNED_KEYS.has(row.key) && !decided.has(row.key))
    .reduce((kept, undecided) => {
      const without = kept.filter((row) => row.key !== undecided.key);
      return reading(without) === wanted ? without : kept;
    }, rows);
};

/**
 * Stored rows keep a `title` only when it's a rename: a title that is just the
 * row's own name (as older websites and the TV's round trip of rows it doesn't
 * own sent) is dropped, so a later rename of the catalog or list shows through.
 */
export const keepRenamedTitles = (rows: StoredRow[], context: HomeRowContext): StoredRow[] => {
  const sourceTitles = new Map(context.sources.map((row) => [row.key, row.title]));
  return rows.map((row) => {
    if (row.title === undefined || sourceTitles.get(row.key) !== row.title) return row;
    return { key: row.key, hidden: row.hidden };
  });
};

/**
 * Drops the rows of addons that are no longer installed from the stored
 * layout. Called after an addon is removed, so the TV's next pull doesn't carry
 * them. A concurrent edit wins: pruning is redone on every read anyway.
 */
export const pruneHomeLayoutForAddons = async (profileId: string): Promise<void> => {
  const current = await getProfileDocument(profileId, "home-layout");
  if (!current) return;
  const stored = readStoredRows(current.document);
  const pruned = pruneRows(stored, await loadHomeRowContext(profileId));
  if (pruned.length === stored.length) return;
  await writeProfileDocument(
    profileId,
    "home-layout",
    { rows: pruned },
    current.version
  );
};
