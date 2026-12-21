import { randomUUID } from "node:crypto";
import { callAiProvider } from "./ai.js";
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

/** A folder row as the page has it, unsaved edits included: what the model is told exists. */
export type FolderRowSummary = { id: string; title: string; folders: string[] };

/** A folder the model described, before its names are looked up. */
export type FolderDraft = DiscoverFields & {
  title: string;
  emoji: string | null;
  media: ("MOVIE" | "TV")[];
  streaming: string[];
};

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
};

const STREAMING_NAMES = Object.values(STREAMING_PROVIDERS).map((provider) => provider.name);

export const buildFolderPrompt = (
  rows: FolderRowSummary[],
  instruction: string,
  context: { region: string; services: string[] }
): string => {
  const existing = rows.slice(0, MAX_DESCRIBED_ROWS).map((row) => ({
    id: row.id,
    title: row.title,
    folders: row.folders.slice(0, MAX_DESCRIBED_FOLDERS),
  }));
  const request = instruction.trim() ||
    "Suggest one or two useful folder rows this profile doesn't have yet, such as a row of genres or one of the user's streaming services.";
  return `You build "Home folders" for a TV app. A folder row sits on the Home screen and holds folders shown as tiles; opening a folder shows the films and shows in it, filled from TMDB.

The folder rows this profile has now:
${existing.length > 0 ? JSON.stringify(existing, null, 1) : "(none)"}

The user's region is ${context.region}.${context.services.length > 0 ? ` The streaming services they use: ${context.services.join(", ")}.` : " They haven't said which streaming services they use."}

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
  - "genres" and "withoutGenres" (only from: ${GENRE_NAMES.join(", ")}), "yearFrom", "yearTo", "keywords" (up to 3 plain TMDB keywords, such as "cyberpunk" or "time travel"), "minRating" (0-10), "language" (two-letter original language, such as "ja"), "sort" ("popular", "rating" or "newest").
- "title": the folder's name (at most ${MAX_SUGGESTED_TITLE} characters); "emoji": one emoji that stands for it, optional.
- A row's "tileShape": "poster" (tall, the default), "landscape" (wide, good for streaming services) or "square".
- If the request asks for something you can't do, do what you can and say what's missing in the summary.

Return ONLY a JSON object, no markdown:
{"summary": "one or two sentences on what you made", "rows": [{"id": "optional", "title": "...", "tileShape": "poster", "folders": [{"title": "...", "emoji": "🎬", "media": "both", "genres": ["Comedy"]}]}]}`;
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
  const raw = answer as { rows?: unknown; summary?: unknown } | null;
  if (!raw || typeof raw !== "object" || !Array.isArray(raw.rows)) throw new AiAnswerError("The AI's answer had no rows in it");
  const summary = typeof raw.summary === "string" ? raw.summary.trim().slice(0, MAX_SUMMARY) : "";
  const known = new Map(rows.map((row) => [row.id, row]));
  const drafts: FolderRowDraft[] = [];
  let total = 0;
  let cut = 0;
  let newRows = 0;
  for (const entry of raw.rows as unknown[]) {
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
    const taken = new Set((existing?.folders ?? []).map((name) => name.trim().toLowerCase()));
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
        ...readDiscoverFields(folder),
      });
    }
    if (folders.length === 0) continue;
    if (!existing) newRows++;
    drafts.push({ rowId: existing?.id ?? null, title, tileShape: readTileShape(item.tileShape), folders });
  }
  return { drafts, summary, cut };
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
export const resolveFolder = async (
  draft: FolderDraft,
  tileShape: TileShape,
  services: TmdbRegionProvider[],
  region: string,
  tmdb: KeywordSearch | null,
  keywordCache: Map<string, Promise<{ id: number; name: string }[]>>
): Promise<SuggestedFolder | string> => {
  const cant = (why: string) => `Couldn't make “${draft.title}”: ${why}.`;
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
  for (const mediaType of draft.media) {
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
    // Newest first would start with titles only announced: those have no votes yet.
    if (draft.sort === "newest" && filters.voteCountGte === undefined) filters.voteCountGte = 10;
    const hasFilter = Object.values(filters).some((value) => typeof value === "number" || (typeof value === "string" && value !== ""));
    if (!hasFilter) return cant("it needs at least one filter, such as a genre or a streaming service");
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
    descriptions.push(providerNames.length > 0 ? described.replace(/^(Films|Shows)/, `$1 on ${providerNames.join(" or ")}`) : described);
  }
  if (sources.length === 0) return cant(lastProblem ?? "TMDB can't fill it");
  // Tabs are named Films and Shows only when there are both; a lone source is the folder.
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

/**
 * Folder rows from a request in plain words, for the rows the page has
 * (`rows`, unsaved edits included). Uses the profile's own account's AI
 * provider; its region and streaming services tell the model what "my
 * services" means. TMDB is asked only for what needs it: keywords, and the
 * region's full list of services (the few the website knows by heart stand in
 * without a key).
 */
export const suggestHomeFolders = async (
  profileId: string,
  rows: FolderRowSummary[],
  instruction: string
): Promise<FolderSuggestion> => {
  const { config, scope } = await providerFor(profileId);
  const owner = await accountOwnerForProfile(profileId);
  const [region, serviceKeys] = await Promise.all([
    getRegionSetting(owner ?? undefined),
    getStreamingProvidersSetting(owner ?? undefined),
  ]);
  const services = serviceKeys.flatMap((key) => (Object.hasOwn(STREAMING_PROVIDERS, key) ? [STREAMING_PROVIDERS[key]!.name] : []));
  const content = await callAiProvider(
    config,
    scope,
    buildFolderPrompt(rows, instruction, { region, services }),
    // About 70 tokens a folder, and room for the summary.
    600 + MAX_SUGGESTED_FOLDERS * 70
  );
  const { drafts, summary, cut } = readFolderAnswer(rows, extractJson(content, "{"));

  let tmdb: (KeywordSearch & ProviderSource) | null = null;
  try {
    tmdb = await getTmdb();
  } catch (error) {
    if (!isTmdbNotConfiguredError(error)) throw error;
  }
  const needsServices = drafts.some((row) => row.folders.some((folder) => folder.streaming.length > 0));
  const catalogue = needsServices ? await regionServices(tmdb, region) : [];
  const keywordCache = new Map<string, Promise<{ id: number; name: string }[]>>();

  const problems: string[] = [];
  const made: SuggestedFolderRow[] = [];
  const additions: FolderSuggestion["additions"] = [];
  for (const draft of drafts) {
    const outcomes = await Promise.all(
      draft.folders.map((folder) => resolveFolder(folder, draft.tileShape, catalogue, region, tmdb, keywordCache))
    );
    const folders = outcomes.filter((o): o is SuggestedFolder => typeof o !== "string");
    problems.push(...outcomes.filter((o): o is string => typeof o === "string"));
    if (folders.length === 0) continue;
    if (draft.rowId) additions.push({ rowId: draft.rowId, folders });
    else made.push({ id: randomUUID(), title: draft.title, pinToTop: false, viewMode: "TABBED_GRID", showAllTab: true, folders });
  }
  const nothing = made.length === 0 && additions.length === 0;
  return {
    summary: joinSummary(
      summary,
      ...problems,
      cut > 0 ? `${cut === 1 ? "One more folder was" : `${cut} more folders were`} left out: one suggestion makes at most ${MAX_NEW_FOLDER_ROWS} rows and ${MAX_SUGGESTED_FOLDERS} folders.` : "",
      nothing ? "Nothing was made." : ""
    ),
    rows: made,
    additions,
  };
};
