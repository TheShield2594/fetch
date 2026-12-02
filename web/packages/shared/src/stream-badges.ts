/**
 * Stream badge packs, as the TV stores them (#1036).
 *
 * A pack is a list of filters — a name, a regular expression matched against a
 * stream's name and details, and how its badge looks — imported from a JSON
 * file somewhere on the web. A profile keeps up to three packs and uses one.
 * They live in the TV settings document as a JSON string under
 * `stream_badge_settings.stream_badge_rules`, the TV's `StreamBadgeRules`
 * serialized with defaults left out; "no packs" is no key at all.
 *
 * This is a port of the TV's `StreamBadgeRules`, `StreamBadgeRulesParser` and
 * the parts of `RegexGuard` that decide what the TV keeps
 * (shared/src/main/kotlin/com/fetch/tv/core/streams/), so a pack imported here
 * is stored exactly as the TV would store it.
 */

import { RE2JS } from "re2js";
import { STREAM_BADGE_FEATURE, readTvValue, withTvValue, withoutTvValue, type TvSettingsDocument } from "./tv-settings.js";

export { STREAM_BADGE_FEATURE };
export const STREAM_BADGE_RULES_KEY = "stream_badge_rules";

/** `STREAM_BADGE_IMPORT_LIMIT` on the TV. */
export const STREAM_BADGE_IMPORT_LIMIT = 3;
/** `STREAM_BADGE_IMPORT_MAX_STORED_BYTES`: one pack, escaped into the settings document. */
export const STREAM_BADGE_IMPORT_MAX_STORED_BYTES = 160 * 1024;
/** `RegexGuard.MAX_BADGE_FILTERS`: the most filters the TV compiles. */
export const MAX_BADGE_FILTERS = 1_000;
/** `RegexGuard.MAX_PATTERN_LENGTH`: longer patterns are skipped. */
export const MAX_BADGE_PATTERN_LENGTH = 1_000;
/** `RegexGuard.MAX_BADGE_IMPORT_BYTES`: the largest pack file the TV downloads. */
export const MAX_BADGE_IMPORT_BYTES = 2 * 1024 * 1024;

export type StreamBadgeFilter = {
  id: string;
  groupId: string;
  name: string;
  pattern: string;
  imageURL: string;
  isEnabled: boolean;
  tagColor: string;
  tagStyle: string;
  textColor: string;
  borderColor: string;
};

export type StreamBadgeGroup = { id: string; name: string; color: string; isExpanded: boolean };

export type StreamBadgeImport = {
  sourceUrl: string;
  filters: StreamBadgeFilter[];
  groups: StreamBadgeGroup[];
  isActive: boolean;
};

export type StreamBadgeRules = { imports: StreamBadgeImport[] };

export const EMPTY_BADGE_RULES: StreamBadgeRules = { imports: [] };

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const str = (value: unknown): string => (typeof value === "string" ? value : "");
const bool = (value: unknown, fallback: boolean): boolean => (typeof value === "boolean" ? value : fallback);

const readFilter = (value: unknown): StreamBadgeFilter => {
  const raw = isRecord(value) ? value : {};
  return {
    id: str(raw.id),
    groupId: str(raw.groupId),
    name: str(raw.name),
    pattern: str(raw.pattern),
    imageURL: str(raw.imageURL),
    isEnabled: bool(raw.isEnabled, true),
    tagColor: str(raw.tagColor),
    tagStyle: str(raw.tagStyle),
    textColor: str(raw.textColor),
    borderColor: str(raw.borderColor),
  };
};

const readGroup = (value: unknown): StreamBadgeGroup => {
  const raw = isRecord(value) ? value : {};
  return { id: str(raw.id), name: str(raw.name), color: str(raw.color), isExpanded: bool(raw.isExpanded, true) };
};

const readImport = (value: unknown): StreamBadgeImport => {
  const raw = isRecord(value) ? value : {};
  return {
    sourceUrl: str(raw.sourceUrl),
    filters: Array.isArray(raw.filters) ? raw.filters.map(readFilter) : [],
    groups: Array.isArray(raw.groups) ? raw.groups.map(readGroup) : [],
    // The TV reads an older `active` too.
    isActive: bool(raw.isActive, bool(raw.active, true)),
  };
};

const sameUrl = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();

/**
 * `StreamBadgeRules.normalized()`: blank or empty packs dropped, one pack per
 * address (the later wins), at most three, and exactly one active — the
 * first marked active, or else the first.
 */
export const normalizeBadgeRules = (rules: StreamBadgeRules): StreamBadgeRules => {
  const imports: StreamBadgeImport[] = [];
  for (const pack of rules.imports) {
    const sourceUrl = pack.sourceUrl.trim();
    if (sourceUrl === "" || pack.filters.length === 0) continue;
    const next = { ...pack, sourceUrl };
    const existing = imports.findIndex((other) => sameUrl(other.sourceUrl, sourceUrl));
    if (existing >= 0) imports[existing] = next;
    else if (imports.length < STREAM_BADGE_IMPORT_LIMIT) imports.push(next);
  }
  if (imports.length === 0) return { imports: [] };
  const active = Math.max(0, imports.findIndex((pack) => pack.isActive));
  return { imports: imports.map((pack, index) => ({ ...pack, isActive: index === active })) };
};

/** The packs the document holds, normalized; none when the key is absent or doesn't parse. */
export const readBadgeRules = (document: TvSettingsDocument): StreamBadgeRules => {
  const raw = readTvValue(document, STREAM_BADGE_FEATURE, STREAM_BADGE_RULES_KEY);
  if (typeof raw !== "string") return { imports: [] };
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!isRecord(parsed) || !Array.isArray(parsed.imports)) return { imports: [] };
    return normalizeBadgeRules({ imports: parsed.imports.map(readImport) });
  } catch {
    return { imports: [] };
  }
};

const FILTER_DEFAULTS: StreamBadgeFilter = readFilter({});
const GROUP_DEFAULTS: StreamBadgeGroup = readGroup({});

/** An object less the fields at their default, as kotlinx writes it (`encodeDefaults = false`). */
const withoutDefaults = <T extends Record<string, unknown>>(value: T, defaults: T): Partial<T> => {
  const out: Partial<T> = {};
  for (const key of Object.keys(value) as (keyof T)[]) {
    if (value[key] !== defaults[key]) out[key] = value[key];
  }
  return out;
};

/** The packs encoded as the TV encodes them. `isActive` is always written (`@EncodeDefault`). */
export const encodeBadgeRules = (rules: StreamBadgeRules): string =>
  JSON.stringify({
    imports: rules.imports.map((pack) => {
      const encoded: Record<string, unknown> = { sourceUrl: pack.sourceUrl };
      if (pack.filters.length > 0) encoded.filters = pack.filters.map((filter) => withoutDefaults(filter, FILTER_DEFAULTS));
      if (pack.groups.length > 0) encoded.groups = pack.groups.map((group) => withoutDefaults(group, GROUP_DEFAULTS));
      encoded.isActive = pack.isActive;
      return encoded;
    }),
  });

/** `document` holding `rules`; with no packs left the key goes, as the TV keeps none for "no packs". */
export const withBadgeRules = (document: TvSettingsDocument, rules: StreamBadgeRules): TvSettingsDocument => {
  const normalized = normalizeBadgeRules(rules);
  if (normalized.imports.length === 0) return withoutTvValue(document, STREAM_BADGE_FEATURE, STREAM_BADGE_RULES_KEY);
  return withTvValue(document, STREAM_BADGE_FEATURE, STREAM_BADGE_RULES_KEY, {
    type: "string",
    value: encodeBadgeRules(normalized),
  });
};

/** How a badge is recognised across downloads of its pack: its id, else its name and pattern. */
const badgeKey = (filter: StreamBadgeFilter): string =>
  filter.id.trim() !== "" ? `id:${filter.id}` : `np:${filter.name}\u0000${filter.pattern}`;

/**
 * `fresh`, a new download of `old`'s pack, with each badge still on or off as
 * it was in `old`. Badges are matched on id, name and pattern together first,
 * then on `badgeKey` alone (a badge renamed upstream); badges alike on a key
 * are matched in turn.
 */
const keepSwitches = (old: StreamBadgeImport, fresh: StreamBadgeImport): StreamBadgeImport => {
  const exact = (filter: StreamBadgeFilter) => `${filter.id}\u0000${filter.name}\u0000${filter.pattern}`;
  const switches: (boolean | undefined)[] = fresh.filters.map(() => undefined);
  const unmatchedOld = new Set(old.filters.map((_, i) => i));
  for (const keyOf of [exact, badgeKey]) {
    const waiting = new Map<string, number[]>();
    for (const i of unmatchedOld) {
      const key = keyOf(old.filters[i]!);
      waiting.set(key, [...(waiting.get(key) ?? []), i]);
    }
    fresh.filters.forEach((filter, i) => {
      if (switches[i] !== undefined) return;
      const match = waiting.get(keyOf(filter))?.shift();
      if (match === undefined) return;
      switches[i] = old.filters[match]!.isEnabled;
      unmatchedOld.delete(match);
    });
  }
  return {
    ...fresh,
    filters: fresh.filters.map((filter, i) => (switches[i] === undefined ? filter : { ...filter, isEnabled: switches[i]! })),
  };
};

/**
 * `StreamBadgeRules.upsert`: `pack` added, or in place of the pack from the
 * same address — keeping which of its badges were switched off — and made the
 * active one unless `activate` is false.
 */
export const upsertBadgePack = (rules: StreamBadgeRules, pack: StreamBadgeImport, activate = true): StreamBadgeRules => {
  const sourceUrl = pack.sourceUrl.trim();
  if (sourceUrl === "") return normalizeBadgeRules(rules);
  const next = { ...pack, sourceUrl, isActive: activate };
  const exists = rules.imports.some((other) => sameUrl(other.sourceUrl, sourceUrl));
  const imports = exists
    ? rules.imports.map((other) => (sameUrl(other.sourceUrl, sourceUrl) ? keepSwitches(other, next) : other))
    : [...rules.imports, next];
  return normalizeBadgeRules({
    imports: activate ? imports.map((other) => ({ ...other, isActive: sameUrl(other.sourceUrl, sourceUrl) })) : imports,
  });
};

/** Whether `rules` already holds three packs, none from `sourceUrl`, so another would be dropped. */
export const isBadgePackLimitReached = (rules: StreamBadgeRules, sourceUrl: string): boolean =>
  rules.imports.length >= STREAM_BADGE_IMPORT_LIMIT && !rules.imports.some((pack) => sameUrl(pack.sourceUrl, sourceUrl));

export const setActiveBadgePack = (rules: StreamBadgeRules, sourceUrl: string): StreamBadgeRules =>
  rules.imports.some((pack) => sameUrl(pack.sourceUrl, sourceUrl))
    ? normalizeBadgeRules({ imports: rules.imports.map((pack) => ({ ...pack, isActive: sameUrl(pack.sourceUrl, sourceUrl) })) })
    : normalizeBadgeRules(rules);

export const removeBadgePack = (rules: StreamBadgeRules, sourceUrl: string): StreamBadgeRules =>
  normalizeBadgeRules({ imports: rules.imports.filter((pack) => !sameUrl(pack.sourceUrl, sourceUrl)) });

/** One badge of one pack turned on or off, by its position in the pack. */
export const setBadgeEnabled = (
  rules: StreamBadgeRules,
  sourceUrl: string,
  filterIndex: number,
  enabled: boolean
): StreamBadgeRules => ({
  imports: rules.imports.map((pack) =>
    sameUrl(pack.sourceUrl, sourceUrl)
      ? { ...pack, filters: pack.filters.map((filter, index) => (index === filterIndex ? { ...filter, isEnabled: enabled } : filter)) }
      : pack
  ),
});

/** Every badge of one pack (or of one of its groups) turned on or off. */
export const setBadgesEnabled = (
  rules: StreamBadgeRules,
  sourceUrl: string,
  enabled: boolean,
  groupId?: string
): StreamBadgeRules => ({
  imports: rules.imports.map((pack) =>
    sameUrl(pack.sourceUrl, sourceUrl)
      ? {
          ...pack,
          filters: pack.filters.map((filter) =>
            groupId === undefined || filter.groupId === groupId ? { ...filter, isEnabled: enabled } : filter
          ),
        }
      : pack
  ),
});

export const activeBadgePack = (rules: StreamBadgeRules): StreamBadgeImport | null =>
  rules.imports.find((pack) => pack.isActive) ?? rules.imports[0] ?? null;

/**
 * `StreamBadgeRulesParser.keepCompilable`: past `MAX_BADGE_FILTERS` enabled
 * filters, the rest go; disabled ones only fill the room left, so a run of
 * disabled filters never pushes an enabled one out. Order is kept.
 */
export const keepCompilableFilters = (filters: StreamBadgeFilter[]): StreamBadgeFilter[] => {
  let enabled = 0;
  const kept: StreamBadgeFilter[] = [];
  for (const filter of filters) {
    if (filter.isEnabled) {
      if (enabled >= MAX_BADGE_FILTERS) continue;
      enabled++;
      kept.push(filter);
    } else if (kept.length < MAX_BADGE_FILTERS) {
      kept.push(filter);
    }
  }
  return kept;
};

const utf8Length = (text: string): number => new TextEncoder().encode(text).length;

/** How many bytes `pack` takes once stored: its JSON, escaped once more into the document's string value. */
export const storedBadgePackBytes = (pack: StreamBadgeImport): number =>
  utf8Length(JSON.stringify(encodeBadgeRules({ imports: [pack] })));

export type BadgePackParse = { ok: true; pack: StreamBadgeImport } | { ok: false; error: string };

/**
 * `StreamBadgeRulesParser.parse`: a pack file read into a pack from
 * `sourceUrl`. Filters without a name or pattern are skipped; a file with none
 * left, or one too big to sync, is refused with a reason to show.
 */
export const parseBadgePack = (sourceUrl: string, payload: string): BadgePackParse => {
  if (utf8Length(payload) > MAX_BADGE_IMPORT_BYTES) {
    return { ok: false, error: `That file is too large (the most is ${MAX_BADGE_IMPORT_BYTES / 1024 / 1024} MB).` };
  }
  let decoded: unknown;
  try {
    decoded = JSON.parse(payload);
  } catch {
    return { ok: false, error: "That isn't a badge pack: the file isn't JSON." };
  }
  if (!isRecord(decoded)) return { ok: false, error: "That isn't a badge pack: expected a JSON object with filters." };

  const filters = (Array.isArray(decoded.filters) ? decoded.filters : [])
    .map(readFilter)
    .map((filter) => ({ ...filter, name: filter.name.trim(), pattern: filter.pattern.trim() }))
    .filter((filter) => filter.name !== "" && filter.pattern !== "");
  if (filters.length === 0) return { ok: false, error: "That badge pack has no usable badges." };

  const pack: StreamBadgeImport = {
    sourceUrl: sourceUrl.trim(),
    filters: keepCompilableFilters(filters),
    groups: (Array.isArray(decoded.groups) ? decoded.groups : []).map(readGroup),
    isActive: true,
  };
  const bytes = storedBadgePackBytes(pack);
  if (bytes > STREAM_BADGE_IMPORT_MAX_STORED_BYTES) {
    return {
      ok: false,
      error: `This badge pack is too large to sync (${Math.floor(bytes / 1024)} KB; the most is ${STREAM_BADGE_IMPORT_MAX_STORED_BYTES / 1024} KB).`,
    };
  }
  return { ok: true, pack };
};

/**
 * The address a pasted pack is kept under. The TV tells packs apart by
 * address, so a pasted one gets a stable stand-in, numbered past any already
 * kept.
 */
export const pastedBadgePackUrl = (rules: StreamBadgeRules): string => {
  for (let n = 1; ; n++) {
    const candidate = `pasted:pack-${n}`;
    if (!rules.imports.some((pack) => sameUrl(pack.sourceUrl, candidate))) return candidate;
  }
};

// ─── Matching, for the preview ───
//
// With RE2 itself (re2js, a port of the engine the TV compiles badge
// patterns with, `RegexGuard`), so a badge matches here exactly when it
// matches on the TV, and in linear time: a pack someone imports can't stall
// the page however its patterns are written, which the browser's own
// backtracking RegExp can't promise.

/** Why a badge won't show on the TV: its pattern is too long, or needs syntax RE2 lacks (lookaround, backreferences). */
export type BadgePatternIssue = "tv-skips";

export type CompiledBadge = { filter: StreamBadgeFilter; test: ((text: string) => boolean) | null; issue: BadgePatternIssue | null };

/**
 * The badge's pattern compiled as the TV compiles it: RE2, case-sensitive
 * unless the pattern says otherwise (`(?i)`), and skipped when it is longer
 * than the TV takes or doesn't compile.
 */
export const compileBadge = (filter: StreamBadgeFilter): CompiledBadge => {
  const pattern = filter.pattern;
  if (pattern.trim() === "" || pattern.length > MAX_BADGE_PATTERN_LENGTH) return { filter, test: null, issue: "tv-skips" };
  try {
    const compiled = RE2JS.compile(pattern);
    return { filter, test: (text) => compiled.matcher(text).find(), issue: null };
  } catch {
    return { filter, test: null, issue: "tv-skips" };
  }
};

/** A badge as a stream card shows it. */
export type MatchedBadge = Pick<StreamBadgeFilter, "name" | "imageURL" | "tagColor" | "tagStyle" | "textColor" | "borderColor">;

/** Preview text is cut to this: a release name, not a document. */
const MAX_PREVIEW_TEXT = 500;

/**
 * The badges the active pack's enabled filters put on a stream named `text`,
 * deduplicated by picture (or name) in pack order, at most `MAX_BADGE_FILTERS`
 * tried, as `StreamBadgeMatcher` does.
 */
export const matchBadges = (rules: StreamBadgeRules, text: string, compiled?: CompiledBadge[]): MatchedBadge[] => {
  const candidate = text.slice(0, MAX_PREVIEW_TEXT);
  if (candidate.trim() === "") return [];
  const list = compiled ?? compileActiveBadges(rules);
  const matched = new Map<string, MatchedBadge>();
  for (const { filter, test } of list) {
    if (!test || !test(candidate)) continue;
    const key = filter.imageURL.trim() || filter.name;
    if (!matched.has(key)) {
      matched.set(key, {
        name: filter.name,
        imageURL: filter.imageURL,
        tagColor: filter.tagColor,
        tagStyle: filter.tagStyle,
        textColor: filter.textColor,
        borderColor: filter.borderColor,
      });
    }
  }
  return [...matched.values()];
};

/** The active pack's enabled badges, compiled once for repeated matching. */
export const compileActiveBadges = (rules: StreamBadgeRules): CompiledBadge[] => {
  const pack = activeBadgePack(normalizeBadgeRules(rules));
  if (!pack) return [];
  return pack.filters
    .filter((filter) => filter.isEnabled && filter.name.trim() !== "" && filter.pattern.trim() !== "")
    .slice(0, MAX_BADGE_FILTERS)
    .map(compileBadge);
};

/** A badge colour (`#rrggbb`, or `#aarrggbb` as Android writes it) as CSS, or null when it isn't one. */
export const badgeColor = (value: string): string | null => {
  const hex = value.trim().replace(/^#/, "");
  if (!/^[0-9a-f]+$/i.test(hex)) return null;
  // Only the TV's two forms, so the preview never shows a colour the TV won't.
  if (hex.length === 6) return `#${hex.toLowerCase()}`;
  if (hex.length === 8) {
    // ARGB, as the TV reads it; CSS wants RGBA.
    return `#${hex.slice(2).toLowerCase()}${hex.slice(0, 2).toLowerCase()}`;
  }
  return null;
};
