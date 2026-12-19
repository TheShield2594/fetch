import { MetadataType } from "@prisma/client";
import { callAiProvider, getAiConfig } from "./ai.js";
import { accountOwnerForProfile, outboundScopeForOwner } from "./integration-owner.js";
import { getTmdb } from "./tmdb-client.js";
import { isTmdbNotConfiguredError } from "./tmdb-errors.js";
import type { HomeRow } from "./home-layout.js";
import type { AiProviderConfig } from "./types.js";
import type { OutboundScope } from "./ssrf.js";

/**
 * The website's AI helpers for arranging a profile, using the provider the
 * profile's account set up for recommendations (lib/ai.ts). Neither saves
 * anything: each returns a proposal that the website shows as an unsaved edit,
 * for the person to keep with Save or drop with Discard.
 *
 * The model's answer is never trusted as given. A layout can only reorder, hide,
 * show and rename rows the profile already has (it can't invent a catalog), and
 * a cover can only be artwork TMDB returns for a title the model named.
 */

export const MAX_INSTRUCTION_LENGTH = 1000;
/** Same limit as the website's rename field. */
export const MAX_SUGGESTED_TITLE = 80;
const MAX_SUMMARY = 500;
export const MAX_COVER_FOLDERS = 12;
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

const providerFor = async (profileId: string): Promise<{ config: AiProviderConfig; scope: OutboundScope }> => {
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

const SOURCE_LABELS: Record<HomeRow["source"], string> = {
  addon: "addon catalog",
  list: "the user's own list",
  collection: "Home folder row",
  builtin: "built into the app",
  other: "made on the TV",
};

export const buildLayoutPrompt = (rows: HomeRow[], instruction: string): string => {
  const described = rows.map((row) => ({
    key: row.key,
    title: row.title,
    ...(row.defaultTitle && row.defaultTitle !== row.title ? { originalTitle: row.defaultTitle } : {}),
    kind: SOURCE_LABELS[row.source],
    ...(row.addonName ? { addon: row.addonName } : {}),
    ...(row.type ? { contentType: row.type } : {}),
    hidden: row.hidden,
    renamable: canRename(row),
  }));
  const request = instruction.trim() ||
    "Improve this Home screen: put what people open most near the top (Continue Watching first), group similar rows, and hide obvious duplicates. Keep it modest.";
  return `You arrange the rows of a TV app's Home screen. These are the only rows that exist, in their current order:

${JSON.stringify(described, null, 1)}

The user asks:
"""
${request.slice(0, MAX_INSTRUCTION_LENGTH)}
"""

Rules:
- Use only the keys above, each at most once, copied exactly. You cannot create rows.
- "hidden": true removes a row from Home; false shows it.
- Only rows with "renamable": true may get a new "title" (at most ${MAX_SUGGESTED_TITLE} characters). Leave "title" out to keep the current name.
- If the request asks for something these rows can't provide, do what you can and say what's missing in the summary.

Return ONLY a JSON object, no markdown:
{"summary": "one or two sentences on what you changed", "rows": [{"key": "...", "hidden": false, "title": "optional"}]}`;
};

/**
 * `current` rearranged as the model's answer says, keeping only what it may
 * change: rows it names in its order (each once), then the ones it left out,
 * as they were. Unknown keys are dropped; a new name is kept only for a row
 * that can be renamed.
 */
export const applyLayoutAnswer = (current: HomeRow[], answer: unknown): { rows: HomeRow[]; summary: string } => {
  const raw = answer as { rows?: unknown; summary?: unknown } | null;
  if (!raw || !Array.isArray(raw.rows)) throw new AiAnswerError("The AI's answer had no rows in it");
  const byKey = new Map(current.map((row) => [row.key, row]));
  const placed: HomeRow[] = [];
  const seen = new Set<string>();
  for (const entry of raw.rows as unknown[]) {
    const item = entry as { key?: unknown; hidden?: unknown; title?: unknown } | null;
    if (typeof item?.key !== "string") continue;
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
  if (placed.length === 0) throw new AiAnswerError("The AI's answer named none of this profile's rows");
  const rest = current.filter((row) => !seen.has(row.key));
  const summary = typeof raw.summary === "string" ? raw.summary.trim().slice(0, MAX_SUMMARY) : "";
  return { rows: [...placed, ...rest], summary };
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

export const suggestHomeLayout = async (
  profileId: string,
  rows: HomeRow[],
  instruction: string
): Promise<{ rows: HomeRow[]; summary: string }> => {
  const { config, scope } = await providerFor(profileId);
  // About 40 tokens a row plus room for the summary.
  const content = await callAiProvider(config, scope, buildLayoutPrompt(rows, instruction), 600 + rows.length * 40);
  return applyLayoutAnswer(rows, extractJson(content, "{"));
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
