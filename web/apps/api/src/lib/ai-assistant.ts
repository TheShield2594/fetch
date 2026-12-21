import { ListKind, MetadataType } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { callAiProvider, getAiConfig } from "./ai.js";
import { accountOwnerForProfile, outboundScopeForOwner } from "./integration-owner.js";
import { getTmdb } from "./tmdb-client.js";
import { isTmdbNotConfiguredError } from "./tmdb-errors.js";
import { builtinRowAbout, listRowKey, type HomeRow } from "./home-layout.js";
import { validateSource } from "./collections.js";
import { parseSmartRules, resolveSmartList, type SmartListRules } from "./smart-lists.js";
import { prisma } from "./prisma.js";
import { BROWSE_GENRES, type TmdbCollectionFilters } from "../tmdb.js";
import type { AiProviderConfig } from "./types.js";
import type { OutboundScope } from "./ssrf.js";
import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import {
  describeAssistantSettings,
  readAssistantChanges,
  type AssistantSettingChange,
} from "@fetch/shared/tv-settings-assistant";

/**
 * The website's AI helpers for arranging a profile, using the provider the
 * profile's account set up for recommendations (lib/ai.ts). Neither saves
 * anything: each returns a proposal that the website shows as an unsaved edit,
 * for the person to keep with Save or drop with Discard.
 *
 * The model's answer is never trusted as given. A layout can only reorder, hide,
 * show and rename rows the profile already has (it can't invent a catalog), and
 * a cover can only be artwork TMDB returns for a title the model named.
 *
 * A layout may also propose new rows (#1649): smart lists, filled from TMDB
 * Discover rules built from the request ("a 90s sci-fi row"). The model names
 * genres, years and keywords in words; this server turns them into TMDB ids and
 * checks the result as a hand-made Discover source and a hand-made smart list
 * are checked (`validateSource`, `parseSmartRules`). Nothing is made until the
 * person confirms: `createProposedRows` checks the rules again and makes them.
 */

export const MAX_INSTRUCTION_LENGTH = 1000;
/** Same limit as the website's rename field. */
export const MAX_SUGGESTED_TITLE = 80;
export const MAX_SUMMARY = 500;
export const MAX_COVER_FOLDERS = 12;
/** New rows one suggestion may propose. */
export const MAX_NEW_ROWS = 3;
const MAX_KEYWORDS = 3;
/** The lists API's limit on a list's description. */
export const MAX_NEW_ROW_DESCRIPTION = 280;
const PICKS_PER_FOLDER = 3;

export class AiNotConfiguredError extends Error {
  constructor() {
    super("No AI provider is set up for this account");
    this.name = "AiNotConfiguredError";
  }
}

/** TMDB was asked for artwork and every lookup failed (not "found nothing"). */
export class ArtworkLookupError extends Error {
  constructor() {
    super("Couldn't look up artwork on TMDB right now. Try again in a moment.");
    this.name = "ArtworkLookupError";
  }
}

/** The model answered, but not with something that can be used. */
export class AiAnswerError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "AiAnswerError";
  }
}

export const providerFor = async (profileId: string): Promise<{ config: AiProviderConfig; scope: OutboundScope }> => {
  // The profile's own account's provider, as for recommendations: never another account's key.
  const owner = await accountOwnerForProfile(profileId);
  const config = owner ? await getAiConfig(owner) : null;
  if (!owner || !config) throw new AiNotConfiguredError();
  return { config, scope: await outboundScopeForOwner(owner) };
};

/** The first balanced JSON value opening with `open` in `content`, parsed. */
export const extractJson = (content: string, open: "{" | "["): unknown => {
  try {
    return JSON.parse(content);
  } catch {
    /* prose around it: find it by bracket matching */
  }
  const close = open === "{" ? "}" : "]";
  const start = content.indexOf(open);
  if (start === -1) throw new AiAnswerError("The AI's answer had no JSON in it");
  let depth = 0;
  let inString = false;
  for (let i = start; i < content.length; i++) {
    const ch = content[i];
    if (inString) {
      if (ch === "\\") i++;
      else if (ch === '"') inString = false;
    } else if (ch === '"') inString = true;
    else if (ch === open) depth++;
    else if (ch === close && --depth === 0) {
      try {
        return JSON.parse(content.slice(start, i + 1));
      } catch {
        throw new AiAnswerError("The AI's answer wasn't valid JSON");
      }
    }
  }
  throw new AiAnswerError("The AI's answer was cut off: raise max_tokens in Settings › AI recommendations");
};

const canRename = (row: HomeRow): boolean => row.source === "addon" && row.defaultTitle !== null;
/** Rows the TV can pin above the rest: addon catalogs and Home folder rows, which it keys. */
const canPin = (row: HomeRow): boolean => row.source === "addon" || row.source === "collection";
/** Rows the TV's hero can take titles from: addon catalogs. */
const canFeedHero = (row: HomeRow): boolean => row.source === "addon";
/** Catalogs one suggestion may tick for the hero. */
export const MAX_HERO_ROWS = 10;

/**
 * The page's pinned rows (in pin order) and hero rows, by row key, unsaved
 * edits included; null when the page can't change them (the TV settings
 * didn't load), so the model isn't offered them.
 */
export type PinState = { pinned: string[]; hero: string[] };

const SOURCE_LABELS: Record<HomeRow["source"], string> = {
  addon: "addon catalog",
  list: "the user's own list",
  collection: "Home folder row",
  builtin: "built into the app",
  other: "made on the TV",
};

export const GENRE_NAMES = Object.keys(BROWSE_GENRES);

/** Folder titles shown to the model per folder row: enough to tell what the row is. */
const MAX_FOLDERS_DESCRIBED = 12;

export const buildLayoutPrompt = (
  rows: HomeRow[],
  instruction: string,
  folderTitles?: Map<string, string[]>,
  pins?: PinState | null
): string => {
  const described = rows.map((row) => ({
    key: row.key,
    title: row.title,
    ...(row.defaultTitle && row.defaultTitle !== row.title ? { originalTitle: row.defaultTitle } : {}),
    kind: SOURCE_LABELS[row.source],
    ...(row.source === "builtin" && builtinRowAbout(row.key) ? { holds: builtinRowAbout(row.key) } : {}),
    ...(row.addonName ? { addon: row.addonName } : {}),
    ...(row.type ? { contentType: row.type } : {}),
    ...(row.source === "collection" && folderTitles?.get(row.key)?.length
      ? { folders: folderTitles.get(row.key)!.slice(0, MAX_FOLDERS_DESCRIBED) }
      : {}),
    hidden: row.hidden,
    renamable: canRename(row),
    ...(pins && canPin(row)
      ? { pinnable: true, ...(pins.pinned.includes(row.key) ? { pinned: pins.pinned.indexOf(row.key) + 1 } : {}) }
      : {}),
    ...(pins && canFeedHero(row) ? { inHero: pins.hero.includes(row.key) } : {}),
  }));
  const pinRules = pins
    ? `
- Pinned rows sit above every other row on the TV, in pin order ("pinned": 1 is first). Only when the request is about pinning, give "pinned": every key that should be pinned, in order (only rows with "pinnable": true; [] unpins all). Leave "pinned" out to keep the pins as they are.
- The hero (the big banner at the top) picks its titles from the rows with "inHero": true. Only when the request is about the hero, give "hero": the keys that should feed it, up to ${MAX_HERO_ROWS} (only rows that have "inHero"). Leave "hero" out to keep it as it is.`
    : "";
  const request = instruction.trim() ||
    "Improve this Home screen: put what people open most near the top (Continue Watching first), group similar rows, and hide obvious duplicates. Keep it modest.";
  return `You arrange the rows of a TV app's Home screen. These are the only rows that exist, in their current order:

${JSON.stringify(described, null, 1)}

The user asks:
"""
${request.slice(0, MAX_INSTRUCTION_LENGTH)}
"""

Rules:
- Use only the keys above, each at most once, copied exactly.
- "hidden": true removes a row from Home; false shows it.
- A "Home folder row" lists the folders it holds in "folders": use them to tell what it is about (genres, streaming services, decades) and to group it with related rows.
- Only rows with "renamable": true may get a new "title" (at most ${MAX_SUGGESTED_TITLE} characters). Leave "title" out to keep the current name.
- Only when the request asks for something no row above provides (such as "a 90s sci-fi row"), you may propose up to ${MAX_NEW_ROWS} new rows in "create". Each is filled from TMDB's catalogue by these filters:
  - "ref": a short name of your own, such as "n1"; put {"key": "new:n1"} in "rows" where it should go.
  - "title": its name (at most ${MAX_SUGGESTED_TITLE} characters); "mediaType": "movie" or "tv".
  - Optional: "genres" and "withoutGenres" (only from: ${GENRE_NAMES.join(", ")}), "yearFrom", "yearTo", "keywords" (up to ${MAX_KEYWORDS} plain TMDB keywords, such as "cyberpunk" or "time travel"), "minRating" (0-10), "language" (two-letter original language, such as "ja"), "sort" ("popular", "rating" or "newest").
  - Give at least one filter. Don't propose a row the rows above already provide.
  The user confirms new rows before they are made.
- If the request asks for something you can't do, do what you can and say what's missing in the summary.${pinRules}

Return ONLY a JSON object, no markdown:
{"summary": "one or two sentences on what you changed", "rows": [{"key": "...", "hidden": false, "title": "optional"}], "create": []${pins ? ', "pinned": ["optional"], "hero": ["optional"]' : ""}}`;
};

/**
 * `current` rearranged as the model's answer says, keeping only what it may
 * change: rows it names in its order (each once), then the ones it left out,
 * as they were. Unknown keys are dropped; a new name is kept only for a row
 * that can be renamed.
 */
export const applyLayoutAnswer = (
  current: HomeRow[],
  answer: unknown
): { rows: HomeRow[]; summary: string; placements: Map<string, string | null> } => {
  const raw = answer as { rows?: unknown; summary?: unknown; create?: unknown } | null;
  if (!raw || !Array.isArray(raw.rows)) throw new AiAnswerError("The AI's answer had no rows in it");
  const byKey = new Map(current.map((row) => [row.key, row]));
  const placed: HomeRow[] = [];
  const seen = new Set<string>();
  // Where each proposed row (`new:<ref>`) was put: after the row placed before it, or first.
  const placements = new Map<string, string | null>();
  for (const entry of raw.rows as unknown[]) {
    const item = entry as { key?: unknown; hidden?: unknown; title?: unknown } | null;
    if (typeof item?.key !== "string") continue;
    if (item.key.startsWith("new:")) {
      const ref = item.key.slice(4);
      if (ref && !placements.has(ref)) placements.set(ref, placed.at(-1)?.key ?? null);
      continue;
    }
    const row = byKey.get(item.key);
    if (!row || seen.has(row.key)) continue;
    seen.add(row.key);
    let title = row.title;
    if (canRename(row) && typeof item.title === "string") {
      const trimmed = item.title.trim().slice(0, MAX_SUGGESTED_TITLE);
      if (trimmed) title = trimmed;
    }
    placed.push({ ...row, hidden: typeof item.hidden === "boolean" ? item.hidden : row.hidden, title });
  }
  const proposesRows = Array.isArray(raw.create) && raw.create.length > 0;
  const changesPins = Array.isArray((raw as { pinned?: unknown }).pinned) || Array.isArray((raw as { hero?: unknown }).hero);
  if (placed.length === 0 && !proposesRows && !changesPins) throw new AiAnswerError("The AI's answer named none of this profile's rows");
  const rest = current.filter((row) => !seen.has(row.key));
  const summary = typeof raw.summary === "string" ? raw.summary.trim().slice(0, MAX_SUMMARY) : "";
  return { rows: [...placed, ...rest], summary, placements };
};

/**
 * `current` arranged as the page's unsaved draft says: the draft is a whole
 * stored layout, so a row sent without a title has its own name (a reset),
 * unlike in a model's answer, where leaving it out means "no rename". Rows the
 * draft doesn't name follow in their current order; unknown keys are dropped.
 */
export const applyDraft = (current: HomeRow[], draft: { key: string; hidden?: boolean; title?: string }[]): HomeRow[] => {
  const byKey = new Map(current.map((row) => [row.key, row]));
  const seen = new Set<string>();
  const placed: HomeRow[] = [];
  for (const entry of draft) {
    const row = byKey.get(entry.key);
    if (!row || seen.has(row.key)) continue;
    seen.add(row.key);
    const title = entry.title?.trim() || (row.defaultTitle ?? row.title);
    placed.push({ ...row, hidden: entry.hidden === true, title });
  }
  return [...placed, ...current.filter((row) => !seen.has(row.key))];
};

/**
 * The model's `pinned` and `hero`, kept only for rows that can take them, each
 * key once: absent (no change) when it left them out or wasn't offered them.
 * Returns how many keys were left out, for the summary.
 */
export const readPinsAnswer = (
  rows: HomeRow[],
  answer: unknown,
  pins: PinState | null
): { pinned?: string[]; hero?: string[]; dropped: number } => {
  if (!pins) return { dropped: 0 };
  const raw = answer as { pinned?: unknown; hero?: unknown } | null;
  const byKey = new Map(rows.map((row) => [row.key, row]));
  let dropped = 0;
  const read = (value: unknown, allowed: (row: HomeRow) => boolean, max: number): string[] | undefined => {
    if (!Array.isArray(value)) return undefined;
    const keys: string[] = [];
    for (const key of value as unknown[]) {
      const row = typeof key === "string" ? byKey.get(key) : undefined;
      if (!row || !allowed(row) || keys.length >= max) dropped++;
      else if (!keys.includes(row.key)) keys.push(row.key);
    }
    return keys;
  };
  const pinned = read(raw?.pinned, canPin, rows.length);
  const hero = read(raw?.hero, canFeedHero, MAX_HERO_ROWS);
  return { ...(pinned ? { pinned } : {}), ...(hero ? { hero } : {}), dropped };
};

/**
 * `pinned` and `hero`: the rows to pin, in order, and the rows to feed the
 * hero, as row keys; present only when the suggestion changes them, for the
 * page to put in its TV settings as an unsaved edit.
 */
export type LayoutSuggestion = { rows: HomeRow[]; summary: string; newRows: ProposedRow[]; pinned?: string[]; hero?: string[] };

export const suggestHomeLayout = async (
  profileId: string,
  rows: HomeRow[],
  instruction: string,
  folderTitles?: Map<string, string[]>,
  pins: PinState | null = null
): Promise<LayoutSuggestion> => {
  const { config, scope } = await providerFor(profileId);
  // About 40 tokens a row (50 with pins), room for the summary and for up to three new rows.
  const content = await callAiProvider(
    config,
    scope,
    buildLayoutPrompt(rows, instruction, folderTitles, pins),
    900 + rows.length * (pins ? 50 : 40)
  );
  const answer = extractJson(content, "{");
  const found = applyLayoutAnswer(rows, answer);
  const { dropped, ...pinChanges } = readPinsAnswer(rows, answer, pins);
  const applied = {
    ...found,
    ...pinChanges,
    summary: joinSummary(
      found.summary,
      dropped > 0 ? `${dropped === 1 ? "One pin or hero row was" : `${dropped} pin or hero rows were`} left out: only catalog and Home folder rows can be pinned, and only catalogs can feed the hero.` : ""
    ),
  };
  const drafts = readProposedRows(answer, applied.placements, applied.rows);
  if (drafts.length === 0) return { rows: applied.rows, summary: applied.summary, newRows: [], ...pinChanges };

  let tmdb: Awaited<ReturnType<typeof getTmdb>> | null = null;
  try {
    tmdb = await getTmdb();
  } catch (error) {
    if (!isTmdbNotConfiguredError(error)) throw error;
  }
  if (!tmdb) {
    return {
      rows: applied.rows,
      newRows: [],
      summary: joinSummary(applied.summary, "New rows need a TMDB key, so none were proposed."),
      ...pinChanges,
    };
  }
  const outcomes = await Promise.all(drafts.map((draft) => resolveProposedRow(draft, tmdb)));
  const newRows = outcomes.filter((o): o is ProposedRow => typeof o !== "string");
  const problems = outcomes.filter((o): o is string => typeof o === "string");
  return { rows: applied.rows, summary: joinSummary(applied.summary, ...problems), newRows, ...pinChanges };
};

export const joinSummary = (...parts: string[]): string =>
  parts.map((part) => part.trim()).filter(Boolean).join(" ").slice(0, MAX_SUMMARY + 400);

// ─── New rows (#1649) ───

/** A new row the person can choose to make: a smart list, placed after `afterKey` (first when null). */
export type ProposedRow = {
  /** The model's name for it, unique within one suggestion. */
  ref: string;
  title: string;
  /** What it holds, in words, for the page's "will create" line and the list's description. */
  description: string;
  rules: SmartListRules;
  afterKey: string | null;
};

type SortChoice = "popular" | "rating" | "newest";

/**
 * The Discover filters the model may name, in words, read loosely from its
 * answer: shared by new Home rows and the Home folders assistant
 * (lib/folder-assistant.ts), and turned into TMDB ids by `resolveDiscover`.
 */
export type DiscoverFields = {
  genres: string[];
  withoutGenres: string[];
  yearFrom: number | null;
  yearTo: number | null;
  keywords: string[];
  minRating: number | null;
  language: string | null;
  sort: SortChoice;
};

/** A proposed row as the model described it, before its keywords are looked up. */
export type ProposedRowDraft = DiscoverFields & {
  ref: string;
  title: string;
  mediaType: "MOVIE" | "TV";
  afterKey: string | null;
};

const MIN_YEAR = 1870;
const MAX_YEAR = 2100;

// Names a model is likely to use for genres that BROWSE_GENRES files under another name.
const GENRE_ALIASES: Record<string, string> = {
  "science fiction": "Sci-Fi",
  "sci fi": "Sci-Fi",
  scifi: "Sci-Fi",
  "sci-fi & fantasy": "Sci-Fi",
  "action & adventure": "Action",
  documentaries: "Documentary",
  "war & politics": "War",
  musical: "Music",
};

const genreName = (raw: string): string | null => {
  const wanted = raw.trim().toLowerCase();
  if (GENRE_ALIASES[wanted]) return GENRE_ALIASES[wanted];
  return GENRE_NAMES.find((name) => name.toLowerCase() === wanted) ?? null;
};

export const stringList = (value: unknown, max: number): string[] =>
  Array.isArray(value)
    ? value.filter((v): v is string => typeof v === "string" && v.trim().length > 0).map((v) => v.trim().slice(0, 100)).slice(0, max)
    : [];

const yearOf = (value: unknown): number | null =>
  Number.isInteger(value) && (value as number) >= MIN_YEAR && (value as number) <= MAX_YEAR ? (value as number) : null;

/** "movie" or "tv" as the model may spell them; null for anything else. */
export const readMediaType = (value: unknown): "MOVIE" | "TV" | null => {
  const media = typeof value === "string" ? value.trim().toLowerCase() : "";
  if (media === "movie" || media === "movies" || media === "film" || media === "films") return "MOVIE";
  if (media === "tv" || media === "series" || media === "show" || media === "shows") return "TV";
  return null;
};

/** The Discover filters of one entry of the model's answer, each cut to what TMDB takes. */
export const readDiscoverFields = (item: Record<string, unknown>): DiscoverFields => {
  let yearFrom = yearOf(item.yearFrom);
  let yearTo = yearOf(item.yearTo);
  if (yearFrom !== null && yearTo !== null && yearFrom > yearTo) [yearFrom, yearTo] = [yearTo, yearFrom];
  const rating = typeof item.minRating === "number" && Number.isFinite(item.minRating) ? Math.min(10, Math.max(0, item.minRating)) : null;
  const language = typeof item.language === "string" && /^[a-z]{2}$/i.test(item.language.trim()) ? item.language.trim().toLowerCase() : null;
  return {
    genres: stringList(item.genres, 5),
    withoutGenres: stringList(item.withoutGenres, 5),
    yearFrom,
    yearTo,
    keywords: stringList(item.keywords, MAX_KEYWORDS),
    minRating: rating && rating > 0 ? rating : null,
    language,
    sort: item.sort === "rating" || item.sort === "newest" ? item.sort : "popular",
  };
};

/**
 * The model's `create` entries, read loosely and cut to what can be made: at
 * most three, each with a title and a media type, placed where `rows` put
 * `new:<ref>` (after the last row when it wasn't placed). Not yet checked as a
 * source: `resolveProposedRow` does that once its keywords are looked up.
 */
export const readProposedRows = (
  answer: unknown,
  placements: Map<string, string | null>,
  rows: HomeRow[]
): ProposedRowDraft[] => {
  const create = (answer as { create?: unknown } | null)?.create;
  if (!Array.isArray(create)) return [];
  const refs = new Set<string>();
  const drafts: ProposedRowDraft[] = [];
  for (const [index, entry] of (create as unknown[]).entries()) {
    if (drafts.length >= MAX_NEW_ROWS) break;
    const item = entry as Record<string, unknown> | null;
    if (!item || typeof item !== "object") continue;
    const title = typeof item.title === "string" ? item.title.trim().slice(0, MAX_SUGGESTED_TITLE) : "";
    const mediaType = readMediaType(item.mediaType);
    if (!title || !mediaType) continue;
    const ref = typeof item.ref === "string" && item.ref.trim() ? item.ref.trim().slice(0, 40) : `#${index}`;
    if (refs.has(ref)) continue;
    refs.add(ref);
    drafts.push({
      ref,
      title,
      mediaType,
      ...readDiscoverFields(item),
      afterKey: placements.has(ref) ? placements.get(ref)! : (rows.at(-1)?.key ?? null),
    });
  }
  // In the order `rows` placed them, so two put in the same place keep theirs; unplaced ones last.
  const order = [...placements.keys()];
  const rank = (ref: string) => (order.includes(ref) ? order.indexOf(ref) : order.length);
  return drafts.sort((a, b) => rank(a.ref) - rank(b.ref));
};

export type KeywordSearch = { searchEntities: (kind: "keyword", query: string) => Promise<{ id: number; name: string }[]> };

const genreIds = (names: string[], mediaType: "MOVIE" | "TV"): { ids: number[]; names: string[] } | string => {
  const media = mediaType === "MOVIE" ? "movie" : "tv";
  const ids: number[] = [];
  const known: string[] = [];
  for (const raw of names) {
    const name = genreName(raw);
    if (!name) return `TMDB has no “${raw}” genre`;
    const id = BROWSE_GENRES[name]?.[media];
    if (id === undefined) return `TMDB has no ${name} genre for ${mediaType === "MOVIE" ? "films" : "shows"}`;
    if (!ids.includes(id)) ids.push(id);
    if (!known.includes(name)) known.push(name);
  }
  return { ids, names: known };
};

export const describeDiscover = (
  draft: DiscoverFields & { mediaType: "MOVIE" | "TV" },
  genres: string[],
  withoutGenres: string[],
  keywords: string[]
): string => {
  const parts = [draft.mediaType === "MOVIE" ? "Films" : "Shows"];
  if (genres.length > 0) parts.push(genres.join(" & "));
  if (withoutGenres.length > 0) parts.push(`not ${withoutGenres.join(" or ")}`);
  if (draft.yearFrom !== null && draft.yearTo !== null) {
    parts.push(draft.yearFrom === draft.yearTo ? String(draft.yearFrom) : `${draft.yearFrom}–${draft.yearTo}`);
  } else if (draft.yearFrom !== null) parts.push(`from ${draft.yearFrom}`);
  else if (draft.yearTo !== null) parts.push(`up to ${draft.yearTo}`);
  if (keywords.length > 0) parts.push(`about ${keywords.join(", ")}`);
  if (draft.minRating !== null) parts.push(`rated ${draft.minRating}+`);
  if (draft.language) parts.push(`in ${draft.language.toUpperCase()}`);
  parts.push(draft.sort === "rating" ? "highest rated first" : draft.sort === "newest" ? "newest first" : "most popular first");
  return parts.join(" · ").slice(0, MAX_NEW_ROW_DESCRIPTION);
};

/**
 * Rules for a new row, checked exactly as a hand-made one is: as a Home
 * folder's TMDB Discover source (`validateSource`) and as a smart list's rules
 * (`parseSmartRules`). A row with no filter at all would be TMDB's whole
 * catalogue, which isn't what anyone asked for, so it is refused too.
 * Returns the rules as they will be saved, or why they can't be.
 */
export const checkProposedRules = (rules: unknown): SmartListRules | string => {
  const raw = rules as { mediaType?: unknown; sortBy?: unknown; filters?: unknown } | null;
  const invalid = validateSource(
    { provider: "tmdb", tmdbSourceType: "DISCOVER", mediaType: raw?.mediaType, sortBy: raw?.sortBy, filters: raw?.filters },
    "rules"
  );
  if (invalid) return invalid;
  const parsed = parseSmartRules(rules);
  if (typeof parsed === "string") return parsed;
  // A filter left empty once trimmed (" ") filters nothing.
  const hasFilter = Object.values(parsed.filters ?? {}).some((value) => typeof value === "number" || (typeof value === "string" && value !== ""));
  if (!hasFilter) return "A new row needs at least one filter";
  return parsed;
};

/** A draft's filters as TMDB takes them, with the names they were found under, for a line describing them. */
export type ResolvedDiscover = {
  sortBy: string;
  filters: TmdbCollectionFilters;
  genreNames: string[];
  withoutGenreNames: string[];
  keywordNames: string[];
};

/**
 * Filters TMDB can run, from ones named in words: genre names as TMDB's ids
 * for the media type, keywords looked up on TMDB (an exact name first, else
 * TMDB's best match). Returns why instead when they can't be, such as a genre
 * TMDB doesn't have for shows. `keywordCache` lets several drafts share lookups.
 */
export const resolveDiscover = async (
  draft: DiscoverFields & { mediaType: "MOVIE" | "TV" },
  tmdb: KeywordSearch | null,
  keywordCache: Map<string, Promise<{ id: number; name: string }[]>> = new Map()
): Promise<ResolvedDiscover | string> => {
  const genres = genreIds(draft.genres, draft.mediaType);
  if (typeof genres === "string") return genres;
  const without = genreIds(draft.withoutGenres, draft.mediaType);
  if (typeof without === "string") return without;

  const keywordIds: number[] = [];
  const keywordNames: string[] = [];
  for (const keyword of draft.keywords) {
    if (!tmdb) return "keywords need a TMDB key";
    const key = keyword.toLowerCase();
    let lookup = keywordCache.get(key);
    if (!lookup) {
      lookup = tmdb.searchEntities("keyword", keyword);
      keywordCache.set(key, lookup);
    }
    let found: { id: number; name: string }[];
    try {
      found = await lookup;
    } catch {
      keywordCache.delete(key);
      return "TMDB didn't answer a keyword lookup; try again";
    }
    const match = found.find((k) => k.name.toLowerCase() === key) ?? found[0];
    // Dropping one quietly would make a row about less than was asked.
    if (!match) return `TMDB has no keyword like “${keyword}”`;
    if (!keywordIds.includes(match.id)) {
      keywordIds.push(match.id);
      keywordNames.push(match.name);
    }
  }

  const filters: TmdbCollectionFilters = {};
  // A comma asks TMDB for every genre named; a bar for any of the keywords.
  if (genres.ids.length > 0) filters.withGenres = genres.ids.join(",");
  if (without.ids.length > 0) filters.withoutGenres = without.ids.join(",");
  if (draft.yearFrom !== null) filters.releaseDateGte = `${draft.yearFrom}-01-01`;
  if (draft.yearTo !== null) filters.releaseDateLte = `${draft.yearTo}-12-31`;
  if (keywordIds.length > 0) filters.withKeywords = keywordIds.join("|");
  if (draft.minRating !== null) filters.voteAverageGte = draft.minRating;
  if (draft.language) filters.withOriginalLanguage = draft.language;
  // Sorted by rating, a title two people rated 10 would come first.
  if (draft.sort === "rating" || draft.minRating !== null) filters.voteCountGte = 200;
  const sortBy =
    draft.sort === "rating"
      ? "vote_average.desc"
      : draft.sort === "newest"
        ? draft.mediaType === "MOVIE" ? "primary_release_date.desc" : "first_air_date.desc"
        : "popularity.desc";
  return { sortBy, filters, genreNames: genres.names, withoutGenreNames: without.names, keywordNames };
};

/**
 * A draft as rules TMDB can run (`resolveDiscover`), checked as a hand-made
 * smart list is. Returns a sentence for the summary instead when it can't be
 * made, such as a genre TMDB doesn't have for shows.
 */
export const resolveProposedRow = async (draft: ProposedRowDraft, tmdb: KeywordSearch): Promise<ProposedRow | string> => {
  const cant = (why: string) => `Couldn't propose “${draft.title}”: ${why}.`;
  const resolved = await resolveDiscover(draft, tmdb);
  if (typeof resolved === "string") return cant(resolved);
  // Newest first with no upper year stops at today's date, but that is worked
  // out each time the list is resolved (TmdbService.discoverUpTo), not saved
  // here, so the list keeps taking in new releases.
  const rules = checkProposedRules({ mediaType: draft.mediaType, sortBy: resolved.sortBy, filters: resolved.filters });
  if (typeof rules === "string") return cant(rules);
  return {
    ref: draft.ref,
    title: draft.title,
    description: describeDiscover(draft, resolved.genreNames, resolved.withoutGenreNames, resolved.keywordNames),
    rules,
    afterKey: draft.afterKey,
  };
};

/** A row the person confirmed, as the page sends it back. */
export type NewRowRequest = { title: string; description?: string; rules: unknown };

/** One of the confirmed rows can't be made as sent. */
export class NewRowError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "NewRowError";
  }
}

/** A confirmation's id, as the page makes it: letters, digits and dashes. */
export const NEW_ROWS_REQUEST_ID_PATTERN = "^[A-Za-z0-9-]{8,64}$";
const NEW_ROWS_KEY_PREFIX = "assistant-rows:";
/** How long a confirmation's id answers a repeat with the lists it made. */
const NEW_ROWS_KEY_RETENTION_MS = 24 * 60 * 60 * 1000;

const newRowsKey = (profileId: string, requestId: string) => `${NEW_ROWS_KEY_PREFIX}${profileId}:${requestId}`;

/**
 * Makes the rows the person confirmed as smart lists on the profile, each
 * checked again first (the page could send anything), and fills them from
 * TMDB before answering, as making a smart list by hand does. Every row is
 * checked before any is made. Returns them as Home rows, in the order asked.
 *
 * [requestId] names the confirmation. Sent again (the answer to the first was
 * lost after the lists were made), it answers with the lists that one made,
 * those still on the profile, instead of making a second set.
 */
const readListIds = (value: string | undefined): string[] => {
  try {
    const parsed: unknown = JSON.parse(value ?? "");
    return Array.isArray(parsed) ? parsed.filter((id): id is string => typeof id === "string") : [];
  } catch {
    return [];
  }
};

export const createProposedRows = async (
  profileId: string,
  requested: NewRowRequest[],
  logger: FastifyBaseLogger,
  requestId?: string
): Promise<HomeRow[]> => {
  const checked = requested.map((row, index) => {
    const title = row.title.trim().slice(0, MAX_SUGGESTED_TITLE);
    if (!title) throw new NewRowError(`rows[${index}] needs a title`);
    const rules = checkProposedRules(row.rules);
    if (typeof rules === "string") throw new NewRowError(`rows[${index}]: ${rules}`);
    const description = row.description?.trim().slice(0, MAX_NEW_ROW_DESCRIPTION) || null;
    return { title, rules, description };
  });
  // Without a key a smart list could never fill: refused before anything is made.
  await getTmdb();

  const key = requestId ? newRowsKey(profileId, requestId) : null;
  if (key) {
    await prisma.kV.deleteMany({
      where: { key: { startsWith: NEW_ROWS_KEY_PREFIX }, updatedAt: { lt: new Date(Date.now() - NEW_ROWS_KEY_RETENTION_MS) } },
    });
  }
  const { lists, replayed } = await prisma.$transaction(async (tx) => {
    if (key) {
      // A repeat sent while the first is still making its lists waits here
      // until that one commits, then finds what it made.
      const claimed = await tx.kV.createMany({ data: [{ key, value: "", updatedAt: new Date() }], skipDuplicates: true });
      if (claimed.count === 0) {
        await tx.$executeRaw`SELECT key FROM "KV" WHERE key = ${key} FOR UPDATE`;
        const row = await tx.kV.findUnique({ where: { key } });
        const ids = readListIds(row?.value);
        const found = await tx.list.findMany({ where: { id: { in: ids }, profileId }, select: { id: true, name: true } });
        const byId = new Map(found.map((list) => [list.id, list]));
        return { lists: ids.flatMap((id) => byId.get(id) ?? []), replayed: true };
      }
    }
    const made: { id: string; name: string }[] = [];
    for (const { title, rules, description } of checked) {
      made.push(
        await tx.list.create({
          data: { name: title, kind: ListKind.smart, profileId, description, rules },
          select: { id: true, name: true },
        })
      );
    }
    if (key) await tx.kV.update({ where: { key }, data: { value: JSON.stringify(made.map((list) => list.id)) } });
    return { lists: made, replayed: false };
  });
  if (replayed) logger.info({ profileId, lists: lists.length }, "A repeated Home assistant confirmation got the lists the first one made");
  // A failure still keeps the list: its first read tries again, as for a hand-made one.
  await Promise.all(
    lists.map((list) =>
      resolveSmartList(list.id, logger).catch((error: unknown) =>
        logger.warn({ err: error, listId: list.id }, "Resolving a new smart list from the Home assistant failed; its first read retries")
      )
    )
  );
  return lists.map((list) => ({
    key: listRowKey(list.id),
    title: list.name,
    defaultTitle: list.name,
    hidden: false,
    source: "list",
    addonName: null,
    type: null,
    available: true,
  }));
};

// ─── Folder covers ───

export type CoverFolder = { id: string; title: string };
export type CoverCandidate = { name: string; year: number | null; type: "movie" | "series"; poster: string | null; backdrop: string | null };
/**
 * `lookupFailed`: no candidates, and at least one of the folder's TMDB lookups
 * failed, so "nothing found" may be wrong; trying again may find some.
 */
export type CoverSuggestion = { id: string; candidates: CoverCandidate[]; lookupFailed?: true };

type Pick = { title: string; year: number | null; type: "movie" | "series" };

export const buildCoverPrompt = (folders: CoverFolder[], rowTitle: string | null): string =>
  `A TV app shows folders as tiles, each with artwork from one well-known film or show that stands for the folder at a glance.${rowTitle ? ` The folders sit in a row called "${rowTitle.slice(0, 100)}".` : ""}

Folders:
${JSON.stringify(folders.map(({ id, title }) => ({ id, title })))}

For each folder pick ${PICKS_PER_FOLDER} widely known titles whose poster or backdrop says what the folder is (for "Action": "Mad Max: Fury Road"; for a studio or franchise, its most recognisable title). Prefer titles with striking, iconic artwork.

Return ONLY a JSON array, no markdown:
[{"id": "folder id", "picks": [{"title": "exact title", "year": 2015, "type": "movie" or "series"}]}]`;

/** The model's picks per folder id: only ids that were asked about, at most three each. */
export const readCoverAnswer = (folders: CoverFolder[], answer: unknown): Map<string, Pick[]> => {
  if (!Array.isArray(answer)) throw new AiAnswerError("The AI's answer wasn't a list of folders");
  const asked = new Set(folders.map((folder) => folder.id));
  const picks = new Map<string, Pick[]>();
  for (const entry of answer as unknown[]) {
    const item = entry as { id?: unknown; picks?: unknown } | null;
    if (typeof item?.id !== "string" || !asked.has(item.id) || picks.has(item.id) || !Array.isArray(item.picks)) continue;
    const valid = (item.picks as unknown[]).flatMap((p): Pick[] => {
      const pick = p as { title?: unknown; year?: unknown; type?: unknown } | null;
      if (typeof pick?.title !== "string" || !pick.title.trim()) return [];
      return [{
        title: pick.title.trim().slice(0, 200),
        year: Number.isInteger(pick.year) ? (pick.year as number) : null,
        type: pick.type === "series" ? "series" : "movie",
      }];
    });
    picks.set(item.id, valid.slice(0, PICKS_PER_FOLDER));
  }
  return picks;
};

/**
 * Artwork for each folder from titles the model picks for its name, looked up
 * on TMDB: the model names films, TMDB supplies the images, so every address
 * returned is a real TMDB image. Titles TMDB can't find, or that have no
 * artwork, are skipped.
 */
export const suggestFolderCovers = async (
  profileId: string,
  folders: CoverFolder[],
  rowTitle: string | null
): Promise<CoverSuggestion[]> => {
  const { config, scope } = await providerFor(profileId);
  const tmdb = await getTmdb();
  const content = await callAiProvider(config, scope, buildCoverPrompt(folders, rowTitle), 300 + folders.length * 120);
  const picks = readCoverAnswer(folders, extractJson(content, "["));

  let lookups = 0;
  let failures = 0;
  const suggestions = await Promise.all(
    folders.map(async (folder): Promise<CoverSuggestion> => {
      let folderFailed = false;
      const found = await Promise.all(
        (picks.get(folder.id) ?? []).map(async (pick): Promise<CoverCandidate | null> => {
          lookups++;
          let results;
          try {
            results = await tmdb.searchArtwork(pick.type === "series" ? MetadataType.series : MetadataType.movie, pick.title);
          } catch (error) {
            if (isTmdbNotConfiguredError(error)) throw error;
            failures++;
            folderFailed = true;
            return null;
          }
          const match = results.find((r) => pick.year !== null && r.year === pick.year) ?? results[0];
          if (!match || (!match.poster && !match.background)) return null;
          return { name: match.name, year: match.year, type: pick.type, poster: match.poster, backdrop: match.background };
        })
      );
      const seen = new Set<string>();
      const candidates = found.filter((c): c is CoverCandidate => {
        if (!c) return false;
        const id = c.backdrop ?? c.poster!;
        if (seen.has(id)) return false;
        seen.add(id);
        return true;
      });
      return candidates.length === 0 && folderFailed
        ? { id: folder.id, candidates, lookupFailed: true }
        : { id: folder.id, candidates };
    })
  );
  // Every lookup failed (a revoked key, TMDB down): that is an error to show,
  // not "no artwork for this name". Some failing among successes is kept.
  if (lookups > 0 && failures === lookups) throw new ArtworkLookupError();
  return suggestions;
};

// ─── TV display settings (#1648) ───

export const buildTvSettingsPrompt = (document: TvSettingsDocument, instruction: string): string => `You adjust the display settings of a TV app for one viewer. These are the only settings you may change, with their current values and the values each may take:

${JSON.stringify(describeAssistantSettings(document), null, 1)}

The user asks:
"""
${instruction.slice(0, MAX_INSTRUCTION_LENGTH)}
"""

Rules:
- Change only settings the request is about, using the ids above copied exactly, each at most once.
- Use only the allowed values: an option's "value" (not its label), true or false, or a number in the range given.
- Playback, subtitles, streams, sync and accounts can't be changed here. If the request asks for something you can't do, change what you can and say what's missing in the summary.

Return ONLY a JSON object, no markdown:
{"summary": "one or two sentences on what you changed", "changes": [{"id": "...", "value": ...}]}`;

export type TvSettingsSuggestion = { summary: string; changes: AssistantSettingChange[] };

/**
 * Display settings for the TV from a request in plain words, as changes to
 * `document` (the page's settings, unsaved edits included). The answer is cut
 * to the allowlist in @fetch/shared/tv-settings-assistant: any other key, and
 * any value the website's form wouldn't offer, is dropped and never saved.
 */
export const suggestTvSettings = async (
  profileId: string,
  document: TvSettingsDocument,
  instruction: string
): Promise<TvSettingsSuggestion> => {
  const { config, scope } = await providerFor(profileId);
  const content = await callAiProvider(config, scope, buildTvSettingsPrompt(document, instruction), 700);
  const answer = extractJson(content, "{") as { summary?: unknown; changes?: unknown } | null;
  if (!answer || typeof answer !== "object" || !Array.isArray(answer.changes)) {
    throw new AiAnswerError("The AI's answer had no changes in it");
  }
  const { changes, dropped } = readAssistantChanges(document, answer.changes);
  const summary = typeof answer.summary === "string" ? answer.summary.trim().slice(0, MAX_SUMMARY) : "";
  const notes = [
    dropped > 0 ? `${dropped === 1 ? "One suggested change was" : `${dropped} suggested changes were`} left out: only display settings, with the values offered here, can be changed this way.` : "",
    changes.length === 0 ? "Nothing needed changing." : "",
  ];
  return { summary: joinSummary(summary, ...notes), changes };
};
