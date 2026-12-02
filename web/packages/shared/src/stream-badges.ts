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

/** `StreamBadgeRules.upsert`: replaces a pack from the same address, or adds it; the new one becomes active. */
export const upsertBadgePack = (rules: StreamBadgeRules, pack: StreamBadgeImport, activate = true): StreamBadgeRules => {
  const sourceUrl = pack.sourceUrl.trim();
  if (sourceUrl === "") return normalizeBadgeRules(rules);
  const next = { ...pack, sourceUrl, isActive: activate };
  const exists = rules.imports.some((other) => sameUrl(other.sourceUrl, sourceUrl));
  const imports = exists
    ? rules.imports.map((other) => (sameUrl(other.sourceUrl, sourceUrl) ? next : other))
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

/** Why a badge won't show on the TV, or can't be tried here; null when it can be matched. */
export type BadgePatternIssue = "tv-skips" | "not-previewed";

export type CompiledBadge = { filter: StreamBadgeFilter; regex: RegExp | null; issue: BadgePatternIssue | null };

/** Syntax RE2 doesn't have, so the TV's `RegexGuard` skips the badge (lookaround, backreferences, possessives). */
const RE2_UNSUPPORTED = /\(\?<?[=!]|\\[1-9]|\\k<|[*+?}]\+/;

/**
 * Whether a pattern could take this browser more than a moment to match: the
 * TV matches in linear time (RE2), but the browser backtracks, so the preview
 * leaves out
 *
 *  - any repeated group (`*`, `+`, `{n,}`, `{n,m}` past one) that holds,
 *    at any depth, another quantifier or an alternation — `(a+)+`,
 *    `(a|aa)*`, `^(a+(b)?)+$` — which can take exponential time; and
 *  - patterns with more than [MAX_UNBOUNDED_QUANTIFIERS] unbounded
 *    quantifiers, which can take polynomial time of that degree.
 *
 * It reads the pattern's structure (escapes and character classes skipped), so
 * nesting can't hide a repeated group the way it could from a single regex.
 */
export const isRiskyPattern = (source: string): boolean => {
  type Group = { risky: boolean };
  const stack: Group[] = [{ risky: false }];
  let unbounded = 0;
  // What the next quantifier applies to: a plain atom, or a just-closed group.
  let lastGroup: Group | null = null;
  let i = 0;
  const top = () => stack[stack.length - 1]!;
  const markOpen = () => {
    for (const group of stack) group.risky = true;
  };
  /** The quantifier at `at`, as [length, repeats more than once, unbounded], or null. */
  const quantifierAt = (at: number): [number, boolean, boolean] | null => {
    const c = source[at];
    if (c === "*") return [1, true, true];
    if (c === "+") return [1, true, true];
    if (c === "?") return [1, false, false];
    if (c === "{") {
      const m = /^\{(\d*)(,?)(\d*)\}/.exec(source.slice(at));
      if (!m) return null;
      const max = m[2] === "" ? Number(m[1] || 0) : m[3] === "" ? Infinity : Number(m[3]);
      return [m[0].length, max > 1, max === Infinity];
    }
    return null;
  };
  while (i < source.length) {
    const c = source[i]!;
    if (c === "\\") {
      i += 2;
      lastGroup = null;
    } else if (c === "[") {
      // A character class is one atom; `]` right after `[` or `[^` is literal.
      let j = i + 1;
      if (source[j] === "^") j++;
      if (source[j] === "]") j++;
      while (j < source.length && source[j] !== "]") j += source[j] === "\\" ? 2 : 1;
      i = j + 1;
      lastGroup = null;
    } else if (c === "(") {
      stack.push({ risky: false });
      i++;
      // `(?:`, `(?i)` and the like: the `?` opens a group, it doesn't repeat anything.
      if (source[i] === "?") {
        i++;
        while (i < source.length && /[a-zA-Z:=!<>]/.test(source[i]!)) i++;
      }
      lastGroup = null;
    } else if (c === ")") {
      const closed = stack.length > 1 ? stack.pop()! : { risky: false };
      if (closed.risky) top().risky = true;
      lastGroup = closed;
      i++;
    } else if (c === "|") {
      top().risky = true;
      lastGroup = null;
      i++;
    } else {
      const quantifier = quantifierAt(i);
      if (quantifier) {
        const [length, repeats, isUnbounded] = quantifier;
        if (isUnbounded) unbounded++;
        if (repeats && lastGroup?.risky) return true;
        markOpen();
        i += length;
        if (source[i] === "?" || source[i] === "+") i++; // lazy or possessive
        lastGroup = null;
      } else {
        lastGroup = null;
        i++;
      }
    }
  }
  return unbounded > MAX_UNBOUNDED_QUANTIFIERS;
};

/** More unbounded quantifiers than this, and a pattern isn't tried in the browser. */
export const MAX_UNBOUNDED_QUANTIFIERS = 3;

/**
 * The badge's pattern as a browser regex, as close to the TV's as one can be:
 * case-sensitive unless the pattern opens with `(?i)`, which RE2 reads and
 * JavaScript doesn't.
 */
export const compileBadge = (filter: StreamBadgeFilter): CompiledBadge => {
  const pattern = filter.pattern;
  if (pattern.trim() === "" || pattern.length > MAX_BADGE_PATTERN_LENGTH || RE2_UNSUPPORTED.test(pattern)) {
    return { filter, regex: null, issue: "tv-skips" };
  }
  let source = pattern;
  let flags = "u";
  const inline = /^\(\?([imsU]+)\)/.exec(source);
  if (inline) {
    if (/[^is]/.test(inline[1]!)) return { filter, regex: null, issue: "not-previewed" };
    source = source.slice(inline[0].length);
    if (inline[1]!.includes("i")) flags += "i";
    if (inline[1]!.includes("s")) flags += "s";
  }
  if (isRiskyPattern(source)) return { filter, regex: null, issue: "not-previewed" };
  try {
    return { filter, regex: new RegExp(source, flags), issue: null };
  } catch {
    try {
      // Some RE2 escapes (`\Q`, `\z`, POSIX classes) aren't valid with `u`.
      return { filter, regex: new RegExp(source, flags.replace("u", "")), issue: null };
    } catch {
      return { filter, regex: null, issue: "not-previewed" };
    }
  }
};

/** A badge as a stream card shows it. */
export type MatchedBadge = Pick<StreamBadgeFilter, "name" | "imageURL" | "tagColor" | "tagStyle" | "textColor" | "borderColor">;

/** Preview text is cut to this, which with [isRiskyPattern] bounds how long a match can take. */
const MAX_PREVIEW_TEXT = 200;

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
  for (const { filter, regex } of list) {
    if (!regex || !regex.test(candidate)) continue;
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
