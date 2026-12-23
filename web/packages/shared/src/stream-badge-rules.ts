/**
 * Where a profile's stream badge packs live in the TV settings document, and
 * what they are: reading, writing and normalizing them. The rest (parsing a
 * pack, editing it, matching) is `stream-badges.ts`, which brings the RE2
 * engine with it; this part is on its own so a page that only reads or writes
 * the settings doesn't download that.
 */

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

export const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const str = (value: unknown): string => (typeof value === "string" ? value : "");
const bool = (value: unknown, fallback: boolean): boolean => (typeof value === "boolean" ? value : fallback);

export const readFilter = (value: unknown): StreamBadgeFilter => {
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

export const readGroup = (value: unknown): StreamBadgeGroup => {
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

export const sameUrl = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();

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

export const FILTER_DEFAULTS: StreamBadgeFilter = readFilter({});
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
