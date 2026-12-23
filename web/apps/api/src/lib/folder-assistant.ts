import { randomUUID } from "node:crypto";
import { buildTasteProfile, callAiProvider, isKidsProfile, refuseKidsProfile } from "./ai.js";
import {
  AiAnswerError,
  GENRE_NAMES,
  MAX_INSTRUCTION_LENGTH,
  MAX_SUGGESTED_TITLE,
  MAX_SUMMARY,
  describeDiscover,
  extractJson,
  joinSummary,
  providerFor,
  readDiscoverFields,
  readMediaType,
  resolveDiscover,
  stringList,
  type DiscoverFields,
  type KeywordSearch,
} from "./ai-assistant.js";
import { MAX_COLLECTIONS, MAX_FOLDERS_PER_COLLECTION, validateSource } from "./collections.js";
import { accountOwnerForProfile } from "./integration-owner.js";
import { getRegionSetting, getStreamingProvidersSetting } from "./settings.js";
import { getTmdb } from "./tmdb-client.js";
import { isTmdbNotConfiguredError } from "./tmdb-errors.js";
import { regionWatchProvidersCache } from "./cache.js";
import { STREAMING_PROVIDERS, type TmdbCollectionFilters, type TmdbRegionProvider } from "../tmdb.js";

/**
 * The Home folders assistant: folder rows built from a request in plain words
 * ("a row of genres", "my streaming services", "80s, 90s and 00s films").
 *
 * As with the Home layout assistant (lib/ai-assistant.ts), the model only
 * describes; nothing it says is saved or trusted as given. It names genres,
 * streaming services, years and keywords in words, and this server turns them
 * into TMDB Discover sources, each checked as a hand-made one is
 * (`validateSource`). The answer is new folder rows, and new folders for rows
 * the page already has, for the page to put in as an unsaved edit: Save keeps
 * them, Discard drops them. Once saved, each row is a `collection:` row that
 * the Home layout assistant can arrange.
 */

/** New folder rows one suggestion may make. */
export const MAX_NEW_FOLDER_ROWS = 3;
/** Folders one suggestion may make in all, across its rows. */
export const MAX_SUGGESTED_FOLDERS = 30;
const MAX_STREAMING_PER_FOLDER = 3;
/** Rows the page describes to the model, and folder titles per row: enough to know what's there. */
export const MAX_DESCRIBED_ROWS = 50;
const MAX_DESCRIBED_FOLDERS = 50;
const TILE_SHAPES = ["POSTER", "LANDSCAPE", "SQUARE"] as const;
type TileShape = (typeof TILE_SHAPES)[number];

const MAX_STUDIOS_PER_FOLDER = 3;
/** Lines describing a folder's sources, and their length, as the model is told them. */
const MAX_DESCRIBED_SOURCES = 4;
const MAX_SOURCE_LINE = 120;
/** Changes to existing rows and folders one suggestion may make. */
export const MAX_FOLDER_EDITS = 40;
/** The collections document's limit on a folder's sources, which a merge keeps to. */
export const MAX_SOURCES_PER_FOLDER = 30;

/** A folder as the page has it: its id (absent from a page from before edits), title and sources in words. */
export type FolderSummary = { id?: string; title: string; sources?: string[] };

/** A folder row as the page has it, unsaved edits included: what the model is told exists. */
export type FolderRowSummary = { id: string; title: string; folders: FolderSummary[] };

/** A folder the model described, before its names are looked up. */
export type FolderDraft = DiscoverFields & {
  title: string;
  emoji: string | null;
  media: ("MOVIE" | "TV")[];
  streaming: string[];
  /** Production companies, by name: "A24", "Pixar". */
  studios: string[];
  /** TV networks, by name: "HBO", "BBC One". Shows only. */
  networks: string[];
};

/**
 * A change to what the page has, checked against it: each id is one the page
 * sent. A merge moves the sources of `from` into `into` (in the same row) and
 * removes `from`; a split is new folders in the row plus a `removeFolder`.
 */
export type FolderEdit =
  | { op: "renameRow"; rowId: string; title: string }
  | { op: "renameFolder"; rowId: string; folderId: string; title: string }
  | { op: "mergeFolders"; rowId: string; into: string; from: string[] }
  | { op: "removeFolder"; rowId: string; folderId: string };

/** What the profile watches and rates, for requests like "more like what I finish". */
export type TasteSummary = { topGenres: string[]; topRated: string[]; recentTitles: string[] };

/** A row the model described: a new one, or more folders for `rowId`, one the page has. */
export type FolderRowDraft = {
  rowId: string | null;
  title: string;
  tileShape: TileShape;
  folders: FolderDraft[];
};

/** A source as the TV keeps one: a TMDB Discover source. */
export type FolderSource = {
  provider: "tmdb";
  tmdbSourceType: "DISCOVER";
  title: string;
  mediaType: "MOVIE" | "TV";
  sortBy: string;
  filters: TmdbCollectionFilters;
};

export type SuggestedFolder = {
  id: string;
  title: string;
  coverEmoji?: string;
  tileShape: TileShape;
  hideTitle: false;
  sources: FolderSource[];
  /** What it holds, in words, for the page's summary of what was made. Not saved. */
  description: string;
};

export type SuggestedFolderRow = {
  id: string;
  title: string;
  pinToTop: false;
  viewMode: "TABBED_GRID";
  showAllTab: true;
  folders: SuggestedFolder[];
};

export type FolderSuggestion = {
  summary: string;
  /** New folder rows, in the shape the TV saves, to be added after the page's rows. */
  rows: SuggestedFolderRow[];
  /** New folders for rows the page already has. */
  additions: { rowId: string; folders: SuggestedFolder[] }[];
  /** Renames, merges and removals in rows the page has, applied before the additions. */
  edits: FolderEdit[];
};

/**
 * TV networks by TMDB id. TMDB has no search for networks, so the assistant
 * knows the ones people build rows from, as the Home folders builder does;
 * `aliases` are other names for them, normalised.
 */
export const TMDB_NETWORKS: { id: number; name: string; aliases?: string[] }[] = [
  { id: 213, name: "Netflix" },
  { id: 49, name: "HBO" },
  { id: 3186, name: "HBO Max", aliases: ["max"] },
  { id: 2739, name: "Disney+", aliases: ["disney", "disneyplus"] },
  { id: 2552, name: "Apple TV+", aliases: ["appletv", "appletvplus", "apple"] },
  { id: 1024, name: "Prime Video", aliases: ["amazon", "amazonprimevideo", "amazonprime"] },
  { id: 453, name: "Hulu" },
  { id: 4330, name: "Paramount+", aliases: ["paramount", "paramountplus"] },
  { id: 3353, name: "Peacock" },
  { id: 174, name: "AMC" },
  { id: 88, name: "FX" },
  { id: 67, name: "Showtime" },
  { id: 318, name: "Starz" },
  { id: 2, name: "ABC" },
  { id: 6, name: "NBC" },
  { id: 16, name: "CBS" },
  { id: 19, name: "FOX" },
  { id: 71, name: "The CW", aliases: ["cw"] },
  { id: 4, name: "BBC One", aliases: ["bbc", "bbc1"] },
  { id: 332, name: "BBC Two", aliases: ["bbc2"] },
  { id: 26, name: "Channel 4" },
  { id: 9, name: "ITV", aliases: ["itv1"] },
  { id: 56, name: "Cartoon Network" },
  { id: 13, name: "Nickelodeon", aliases: ["nick"] },
  { id: 54, name: "Disney Channel" },
  { id: 64, name: "Discovery", aliases: ["discoverychannel"] },
  { id: 43, name: "National Geographic", aliases: ["natgeo"] },
  { id: 1, name: "Fuji TV" },
  { id: 98, name: "TV Tokyo" },
  { id: 614, name: "Crunchyroll" },
];

/** The network named, by its name or another name for it, or null. */
export const matchNetwork = (name: string): { id: number; name: string } | null => {
  const wanted = normalise(name);
  if (!wanted) return null;
  return (
    TMDB_NETWORKS.find((n) => normalise(n.name) === wanted) ??
    TMDB_NETWORKS.find((n) => n.aliases?.includes(wanted)) ??
    null
  );
};

const STREAMING_NAMES = Object.values(STREAMING_PROVIDERS).map((provider) => provider.name);

const describeTaste = (taste: TasteSummary | null): string => {
  if (!taste || (taste.topGenres.length === 0 && taste.topRated.length === 0 && taste.recentTitles.length === 0)) {
    return "There's no watch history or ratings yet.";
  }
  return `What they watch:
- Top genres: ${taste.topGenres.join(", ") || "unknown"}
- Rated highly: ${taste.topRated.slice(0, 10).join(", ") || "none yet"}
- Watched lately: ${taste.recentTitles.slice(0, 15).join(", ") || "nothing yet"}`;
};

export const buildFolderPrompt = (
  rows: FolderRowSummary[],
  instruction: string,
  context: { region: string; services: string[]; taste?: TasteSummary | null }
): string => {
  const existing = rows.slice(0, MAX_DESCRIBED_ROWS).map((row) => ({
    id: row.id,
    title: row.title,
    folders: row.folders.slice(0, MAX_DESCRIBED_FOLDERS).map((folder) => ({
      ...(folder.id ? { id: folder.id } : {}),
      title: folder.title,
      ...(folder.sources?.length
        ? { sources: folder.sources.slice(0, MAX_DESCRIBED_SOURCES).map((line) => line.slice(0, MAX_SOURCE_LINE)) }
        : {}),
    })),
  }));
  const request = instruction.trim() ||
    "Suggest one or two useful folder rows this profile doesn't have yet, such as a row of genres or one of the user's streaming services.";
  return `You build "Home folders" for a TV app. A folder row sits on the Home screen and holds folders shown as tiles; opening a folder shows the films and shows in it, filled from TMDB.

The folder rows this profile has now:
${existing.length > 0 ? JSON.stringify(existing, null, 1) : "(none)"}

The user's region is ${context.region}.${context.services.length > 0 ? ` The streaming services they use: ${context.services.join(", ")}.` : " They haven't said which streaming services they use."}
${describeTaste(context.taste ?? null)}

The user asks:
"""
${request.slice(0, MAX_INSTRUCTION_LENGTH)}
"""

Rules:
- Make up to ${MAX_NEW_FOLDER_ROWS} new rows, with up to ${MAX_SUGGESTED_FOLDERS} folders in all. To add folders to a row above instead, give its "id" copied exactly; leave "id" out for a new row.
- Don't repeat a folder a row already has.
- Each folder is filled by these filters; give at least one:
  - "media": "movie", "tv" or "both" (both makes one tab for films and one for shows).
  - "streaming": up to ${MAX_STREAMING_PER_FOLDER} streaming service names, as people call them (such as ${STREAMING_NAMES.slice(0, 5).join(", ")}). Titles available on any of them, in the user's region.
  - "studios": up to ${MAX_STUDIOS_PER_FOLDER} production companies (such as "A24", "Pixar", "Studio Ghibli", "Marvel Studios"): titles any of them made.
  - "networks": up to ${MAX_STUDIOS_PER_FOLDER} TV networks a show first aired on, only from: ${TMDB_NETWORKS.map((n) => n.name).join(", ")}. Shows only. For where something streams now, use "streaming" instead.
  - "genres" and "withoutGenres" (only from: ${GENRE_NAMES.join(", ")}), "yearFrom", "yearTo", "keywords" (up to 3 plain TMDB keywords, such as "cyberpunk" or "time travel"), "minRating" (0-10), "language" (two-letter original language, such as "ja"), "sort" ("popular", "rating" or "newest").
- "title": the folder's name (at most ${MAX_SUGGESTED_TITLE} characters); "emoji": one emoji that stands for it, optional.
- A row's "tileShape": "poster" (tall, the default), "landscape" (wide, good for streaming services) or "square".
- For a request about what they watch ("more like what I finish"), base the folders on the genres, studios and keywords of what they watch and rate highly, not on the titles themselves.
- To improve the rows above (only when asked to tidy, fix or improve them, or to change one by name), put changes in "edits", using ids copied exactly, up to ${MAX_FOLDER_EDITS}:
  - {"op": "renameRow", "rowId": "...", "title": "..."}
  - {"op": "renameFolder", "rowId": "...", "folderId": "...", "title": "..."}
  - {"op": "mergeFolders", "rowId": "...", "into": "folder id", "from": ["folder id"]}: for duplicates or near-duplicates in one row; the sources of "from" move into "into".
  - {"op": "removeFolder", "rowId": "...", "folderId": "..."}: to split an overloaded folder, add the smaller folders to its row in "rows" and remove it.
- If the request asks for something you can't do, do what you can and say what's missing in the summary.

Return ONLY a JSON object, no markdown:
{"summary": "one or two sentences on what you did", "rows": [{"id": "optional", "title": "...", "tileShape": "poster", "folders": [{"title": "...", "emoji": "🎬", "media": "both", "genres": ["Comedy"]}]}], "edits": []}`;
};

const readTileShape = (value: unknown): TileShape => {
  const shape = typeof value === "string" ? value.trim().toUpperCase() : "";
  return (TILE_SHAPES as readonly string[]).includes(shape) ? (shape as TileShape) : "POSTER";
};

const readMedia = (value: unknown): ("MOVIE" | "TV")[] => {
  if (typeof value === "string" && ["both", "all", "movie,tv", "movies and shows"].includes(value.trim().toLowerCase())) {
    return ["MOVIE", "TV"];
  }
  const one = readMediaType(value);
  return one ? [one] : ["MOVIE", "TV"];
};

/** One emoji (a few code points at most, so a flag or a skin tone fits), else none. */
const readEmoji = (value: unknown): string | null => {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed && [...trimmed].length <= 8 && !/[A-Za-z0-9<>]/.test(trimmed) ? trimmed : null;
};

/**
 * The model's rows, read loosely and cut to what can be made: a row naming an
 * id the page has adds to it (once), any other is new, up to
 * MAX_NEW_FOLDER_ROWS; folders past MAX_SUGGESTED_FOLDERS in all, or past what
 * a row can hold, are left out. Folders with no title are skipped, as are rows
 * left with no folders.
 */
export const readFolderAnswer = (
  rows: FolderRowSummary[],
  answer: unknown
): { drafts: FolderRowDraft[]; summary: string; cut: number } => {
  const raw = answer as { rows?: unknown; summary?: unknown; edits?: unknown } | null;
  if (!raw || typeof raw !== "object" || (!Array.isArray(raw.rows) && !Array.isArray(raw.edits))) {
    throw new AiAnswerError("The AI's answer had no rows in it");
  }
  const summary = typeof raw.summary === "string" ? raw.summary.trim().slice(0, MAX_SUMMARY) : "";
  const known = new Map(rows.map((row) => [row.id, row]));
  const drafts: FolderRowDraft[] = [];
  let total = 0;
  let cut = 0;
  let newRows = 0;
  for (const entry of Array.isArray(raw.rows) ? (raw.rows as unknown[]) : []) {
    const item = entry as Record<string, unknown> | null;
    if (!item || typeof item !== "object" || !Array.isArray(item.folders)) continue;
    const existing = typeof item.id === "string" ? known.get(item.id) : undefined;
    if (existing && drafts.some((d) => d.rowId === existing.id)) continue;
    const title = existing?.title ?? (typeof item.title === "string" ? item.title.trim().slice(0, MAX_SUGGESTED_TITLE) : "");
    if (!title) continue;
    if (!existing && (newRows >= MAX_NEW_FOLDER_ROWS || rows.length + newRows >= MAX_COLLECTIONS)) {
      cut += item.folders.length;
      continue;
    }
    const room = MAX_FOLDERS_PER_COLLECTION - (existing?.folders.length ?? 0);
    const taken = new Set((existing?.folders ?? []).map((folder) => folder.title.trim().toLowerCase()));
    const folders: FolderDraft[] = [];
    for (const f of item.folders as unknown[]) {
      const folder = f as Record<string, unknown> | null;
      if (!folder || typeof folder !== "object") continue;
      const name = typeof folder.title === "string" ? folder.title.trim().slice(0, MAX_SUGGESTED_TITLE) : "";
      if (!name || taken.has(name.toLowerCase())) continue;
      if (total >= MAX_SUGGESTED_FOLDERS || folders.length >= room) {
        cut++;
        continue;
      }
      taken.add(name.toLowerCase());
      total++;
      folders.push({
        title: name,
        emoji: readEmoji(folder.emoji),
        media: readMedia(folder.media ?? folder.mediaType),
        streaming: stringList(folder.streaming, MAX_STREAMING_PER_FOLDER),
        studios: stringList(folder.studios, MAX_STUDIOS_PER_FOLDER),
        networks: stringList(folder.networks, MAX_STUDIOS_PER_FOLDER),
        ...readDiscoverFields(folder),
      });
    }
    if (folders.length === 0) continue;
    if (!existing) newRows++;
    drafts.push({ rowId: existing?.id ?? null, title, tileShape: readTileShape(item.tileShape), folders });
  }
  return { drafts, summary, cut };
};

/**
 * The model's `edits`, kept only where they name rows and folders the page
 * sent (by id), at most MAX_FOLDER_EDITS. A folder is changed by one edit at
 * most, and a merge's folders must be in its row. Returns how many were left
 * out, for the summary.
 */
export const readFolderEdits = (rows: FolderRowSummary[], answer: unknown): { edits: FolderEdit[]; dropped: number } => {
  const raw = (answer as { edits?: unknown } | null)?.edits;
  if (!Array.isArray(raw)) return { edits: [], dropped: 0 };
  const byId = new Map(rows.map((row) => [row.id, new Set(row.folders.flatMap((f) => (f.id ? [f.id] : [])))]));
  const edits: FolderEdit[] = [];
  const touched = new Set<string>();
  const renamedRows = new Set<string>();
  let dropped = 0;
  const title = (value: unknown) => (typeof value === "string" ? value.trim().slice(0, MAX_SUGGESTED_TITLE) : "");
  for (const entry of raw as unknown[]) {
    const item = entry as Record<string, unknown> | null;
    const rowId = typeof item?.rowId === "string" ? item.rowId : "";
    const folders = byId.get(rowId);
    const ok = (() => {
      if (!item || !folders || edits.length >= MAX_FOLDER_EDITS) return false;
      const folderId = typeof item.folderId === "string" ? item.folderId : "";
      switch (item.op) {
        case "renameRow": {
          const name = title(item.title);
          if (!name || renamedRows.has(rowId)) return false;
          renamedRows.add(rowId);
          edits.push({ op: "renameRow", rowId, title: name });
          return true;
        }
        case "renameFolder": {
          const name = title(item.title);
          if (!name || !folders.has(folderId) || touched.has(folderId)) return false;
          touched.add(folderId);
          edits.push({ op: "renameFolder", rowId, folderId, title: name });
          return true;
        }
        case "removeFolder":
          if (!folders.has(folderId) || touched.has(folderId)) return false;
          touched.add(folderId);
          edits.push({ op: "removeFolder", rowId, folderId });
          return true;
        case "mergeFolders": {
          const into = typeof item.into === "string" ? item.into : "";
          const from = [...new Set(Array.isArray(item.from) ? item.from.filter((id): id is string => typeof id === "string") : [])].filter(
            (id) => id !== into
          );
          if (!folders.has(into) || touched.has(into) || from.length === 0) return false;
          if (from.some((id) => !folders.has(id) || touched.has(id))) return false;
          for (const id of [into, ...from]) touched.add(id);
          edits.push({ op: "mergeFolders", rowId, into, from });
          return true;
        }
        default:
          return false;
      }
    })();
    if (!ok) dropped++;
  }
  return { edits, dropped };
};

// ─── Streaming services ───

const normalise = (name: string): string =>
  name.toLowerCase().replace(/\+/g, "plus").replace(/&/g, "and").replace(/[^a-z0-9]/g, "");

// Names people use for a service TMDB lists under another, normalised.
const SERVICE_ALIASES: Record<string, string[]> = {
  max: ["hbomax", "hbo"],
  amazonprimevideo: ["primevideo", "amazonprime", "amazon", "prime"],
  appletvplus: ["appletv", "apple"],
  disneyplus: ["disney"],
  paramountplus: ["paramount"],
  peacockpremium: ["peacock"],
};

/**
 * The service TMDB lists for the region under `name`: the same name first,
 * then a known other name for it, then the first in the region's order whose
 * name starts with it ("Netflix" over "Netflix Standard with Ads"). Null when
 * the region has none like it.
 */
export const matchStreamingService = (name: string, providers: TmdbRegionProvider[]): TmdbRegionProvider | null => {
  const wanted = normalise(name);
  if (!wanted) return null;
  const exact = providers.find((p) => normalise(p.name) === wanted);
  if (exact) return exact;
  for (const [canonical, aliases] of Object.entries(SERVICE_ALIASES)) {
    if (!aliases.includes(wanted)) continue;
    const found = providers.find((p) => normalise(p.name) === canonical);
    if (found) return found;
  }
  return providers.find((p) => normalise(p.name).startsWith(wanted)) ?? null;
};

type ProviderSource = { regionWatchProviders: (type: "movie" | "tv", region: string) => Promise<TmdbRegionProvider[]>; getLanguage: () => string };

/**
 * Every service TMDB lists for the region, films' and shows' together, from
 * the cache the Home folders builder's picker fills. When TMDB can't be asked,
 * the few services the website knows by heart, so a request for Netflix still
 * works.
 */
const regionServices = async (tmdb: ProviderSource | null, region: string): Promise<TmdbRegionProvider[]> => {
  const known = Object.values(STREAMING_PROVIDERS).map(({ id, name }) => ({ id, name, logo: null }));
  if (!tmdb) return known;
  const lists = await Promise.all(
    (["movie", "tv"] as const).map(async (type) => {
      const key = `${type}:${region}:${tmdb.getLanguage()}`;
      const cached = regionWatchProvidersCache.get(key);
      if (cached) return cached;
      try {
        const providers = await tmdb.regionWatchProviders(type, region);
        regionWatchProvidersCache.set(key, providers);
        return providers;
      } catch {
        return [];
      }
    })
  );
  const merged = new Map<number, TmdbRegionProvider>();
  for (const provider of lists.flat()) if (!merged.has(provider.id)) merged.set(provider.id, provider);
  return merged.size > 0 ? [...merged.values()] : known;
};

// ─── Making the folders ───

const mediaWord = (media: "MOVIE" | "TV") => (media === "MOVIE" ? "Films" : "Shows");

/**
 * A folder's sources: one TMDB Discover source per media type it asked for,
 * each checked as a hand-made one is. A media type TMDB can't fill as asked
 * (no Horror genre for shows) is left out while another can be; the folder is
 * refused, with why, when none can. A folder with no filter at all would be
 * TMDB's whole catalogue, which no one asked for, so it is refused too.
 */
type EntityCache = Map<string, Promise<{ id: number; name: string }[]>>;

/** A production company by name on TMDB: one with that exact name first, else TMDB's best match. */
const findStudio = async (name: string, tmdb: CompanySearch, cache: EntityCache): Promise<{ id: number; name: string } | string> => {
  const key = name.toLowerCase();
  let lookup = cache.get(key);
  if (!lookup) {
    lookup = tmdb.searchEntities("company", name);
    cache.set(key, lookup);
  }
  try {
    const found = await lookup;
    return found.find((c) => c.name.toLowerCase() === key) ?? found[0] ?? `TMDB has no studio like “${name}”`;
  } catch {
    cache.delete(key);
    return "TMDB didn't answer a studio lookup; try again";
  }
};

type CompanySearch = { searchEntities: (kind: "company" | "keyword", query: string) => Promise<{ id: number; name: string }[]> };

export const resolveFolder = async (
  draft: FolderDraft,
  tileShape: TileShape,
  services: TmdbRegionProvider[],
  region: string,
  tmdb: (KeywordSearch & CompanySearch) | null,
  keywordCache: EntityCache,
  studioCache: EntityCache = new Map()
): Promise<SuggestedFolder | string> => {
  const cant = (why: string) => `Couldn't make “${draft.title}”: ${why}.`;
  const studioIds: number[] = [];
  const studioNames: string[] = [];
  for (const name of draft.studios) {
    if (!tmdb) return cant("studios need a TMDB key");
    const found = await findStudio(name, tmdb, studioCache);
    if (typeof found === "string") return cant(found);
    if (!studioIds.includes(found.id)) {
      studioIds.push(found.id);
      studioNames.push(found.name);
    }
  }
  const networkIds: number[] = [];
  const networkNames: string[] = [];
  for (const name of draft.networks) {
    const found = matchNetwork(name);
    if (!found) return cant(`“${name}” isn't a TV network the assistant knows; add it by hand as a TV network source`);
    if (!networkIds.includes(found.id)) {
      networkIds.push(found.id);
      networkNames.push(found.name);
    }
  }
  const providerIds: number[] = [];
  const providerNames: string[] = [];
  for (const name of draft.streaming) {
    const found = matchStreamingService(name, services);
    if (!found) return cant(`TMDB lists no “${name}” service in ${region}`);
    if (!providerIds.includes(found.id)) {
      providerIds.push(found.id);
      providerNames.push(found.name);
    }
  }

  const sources: FolderSource[] = [];
  const descriptions: string[] = [];
  let lastProblem: string | null = null;
  // A network only airs shows: a folder of one asked for films and shows is a folder of shows.
  const media = networkIds.length > 0 ? draft.media.filter((m) => m === "TV") : draft.media;
  if (media.length === 0) return cant("TV networks only have shows");
  for (const mediaType of media) {
    const resolved = await resolveDiscover({ ...draft, mediaType }, tmdb, keywordCache);
    if (typeof resolved === "string") {
      lastProblem = resolved;
      continue;
    }
    const filters: TmdbCollectionFilters = { ...resolved.filters };
    // A bar asks TMDB for titles on any of the services; ids only mean something with a region.
    if (providerIds.length > 0) {
      filters.watchRegion = region;
      filters.withWatchProviders = providerIds.join("|");
    }
    // Bars again: made by any of the studios, first aired on any of the networks.
    if (studioIds.length > 0) filters.withCompanies = studioIds.join("|");
    if (networkIds.length > 0) filters.withNetworks = networkIds.join("|");
    // Newest first would start with titles only announced: those have no votes yet.
    if (draft.sort === "newest" && filters.voteCountGte === undefined) filters.voteCountGte = 10;
    const hasFilter = Object.values(filters).some((value) => typeof value === "number" || (typeof value === "string" && value !== ""));
    if (!hasFilter) return cant("it needs at least one filter, such as a genre, a studio or a streaming service");
    const source: FolderSource = {
      provider: "tmdb",
      tmdbSourceType: "DISCOVER",
      title: mediaWord(mediaType),
      mediaType,
      sortBy: resolved.sortBy,
      filters,
    };
    const invalid = validateSource(source, draft.title);
    if (invalid) {
      lastProblem = invalid;
      continue;
    }
    sources.push(source);
    const described = describeDiscover({ ...draft, mediaType }, resolved.genreNames, resolved.withoutGenreNames, resolved.keywordNames);
    const from = [
      studioNames.length > 0 ? `by ${studioNames.join(" or ")}` : "",
      networkNames.length > 0 ? `from ${networkNames.join(" or ")}` : "",
      providerNames.length > 0 ? `on ${providerNames.join(" or ")}` : "",
    ].filter(Boolean);
    descriptions.push(from.length > 0 ? described.replace(/^(Films|Shows)/, `$1 ${from.join(" ")}`) : described);
  }
  if (sources.length === 0) return cant(lastProblem ?? "TMDB can't fill it");
  // Tabs are named Films and Shows only when there are both; a lone source is the folder.
  // (A network folder asked for both ends up with shows alone.)
  if (sources.length === 1) sources[0]!.title = draft.title;
  return {
    id: randomUUID(),
    title: draft.title,
    ...(draft.emoji ? { coverEmoji: draft.emoji } : {}),
    tileShape,
    hideTitle: false,
    sources,
    description: descriptions.join("; "),
  };
};

/** What a profile watches and rates, for the prompt; null for a kids profile. */
const readTaste = async (profileId: string): Promise<TasteSummary | null> => {
  if (await isKidsProfile(profileId)) return null;
  const { topGenres, topRated, recentTitles } = await buildTasteProfile(profileId);
  return { topGenres, topRated, recentTitles };
};

/**
 * Folder rows from a request in plain words, for the rows the page has
 * (`rows`, unsaved edits included): new rows, new folders for its rows, and
 * renames, merges and removals in them. Uses the profile's own account's AI
 * provider; its region and streaming services tell the model what "my
 * services" means, and the profile's watching and ratings what "more like
 * what I watch" does, except a kids profile's, which is never sent. TMDB is asked only for what needs it: keywords, studios
 * and the region's full list of services (the few the website knows by heart
 * stand in without a key).
 */
export const suggestHomeFolders = async (
  profileId: string,
  rows: FolderRowSummary[],
  instruction: string
): Promise<FolderSuggestion> => {
  const { config, scope } = await providerFor(profileId);
  const owner = await accountOwnerForProfile(profileId);
  const [region, serviceKeys, taste] = await Promise.all([
    getRegionSetting(owner ?? undefined),
    getStreamingProvidersSetting(owner ?? undefined),
    // A request goes ahead without it: it only helps requests about what they watch.
    readTaste(profileId).catch(() => null),
  ]);
  const services = serviceKeys.flatMap((key) => (Object.hasOwn(STREAMING_PROVIDERS, key) ? [STREAMING_PROVIDERS[key]!.name] : []));
  const content = await callAiProvider(
    config,
    scope,
    buildFolderPrompt(rows, instruction, { region, services, taste }),
    // About 70 tokens a folder, 30 an edit, and room for the summary.
    600 + MAX_SUGGESTED_FOLDERS * 70 + MAX_FOLDER_EDITS * 30,
    taste ? () => refuseKidsProfile(profileId) : undefined
  );
  const answer = extractJson(content, "{");
  const { drafts, summary, cut } = readFolderAnswer(rows, answer);
  const { edits, dropped } = readFolderEdits(rows, answer);

  let tmdb: Awaited<ReturnType<typeof getTmdb>> | null = null;
  try {
    tmdb = await getTmdb();
  } catch (error) {
    if (!isTmdbNotConfiguredError(error)) throw error;
  }
  const needsServices = drafts.some((row) => row.folders.some((folder) => folder.streaming.length > 0));
  const catalogue = needsServices ? await regionServices(tmdb, region) : [];
  const keywordCache: EntityCache = new Map();
  const studioCache: EntityCache = new Map();

  const problems: string[] = [];
  const made: SuggestedFolderRow[] = [];
  const additions: FolderSuggestion["additions"] = [];
  for (const draft of drafts) {
    const outcomes = await Promise.all(
      draft.folders.map((folder) => resolveFolder(folder, draft.tileShape, catalogue, region, tmdb, keywordCache, studioCache))
    );
    const folders = outcomes.filter((o): o is SuggestedFolder => typeof o !== "string");
    problems.push(...outcomes.filter((o): o is string => typeof o === "string"));
    if (folders.length === 0) continue;
    if (draft.rowId) additions.push({ rowId: draft.rowId, folders });
    else made.push({ id: randomUUID(), title: draft.title, pinToTop: false, viewMode: "TABBED_GRID", showAllTab: true, folders });
  }
  const nothing = made.length === 0 && additions.length === 0 && edits.length === 0;
  return {
    summary: joinSummary(
      summary,
      ...problems,
      cut > 0 ? `${cut === 1 ? "One more folder was" : `${cut} more folders were`} left out: one suggestion makes at most ${MAX_NEW_FOLDER_ROWS} rows and ${MAX_SUGGESTED_FOLDERS} folders.` : "",
      dropped > 0 ? `${dropped === 1 ? "One change" : `${dropped} changes`} to your folders didn't match them and ${dropped === 1 ? "was" : "were"} left out.` : "",
      nothing ? "Nothing was made." : ""
    ),
    rows: made,
    additions,
    edits,
  };
};
