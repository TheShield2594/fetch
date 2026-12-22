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
 * (shared/src/{commonMain,jvmMain}/kotlin/com/fetch/tv/core/streams/), so a pack imported here
 * is stored exactly as the TV would store it.
 */

import { RE2JS } from "re2js";
import {
  STREAM_BADGE_IMPORT_LIMIT,
  STREAM_BADGE_IMPORT_MAX_STORED_BYTES,
  MAX_BADGE_FILTERS,
  MAX_BADGE_PATTERN_LENGTH,
  MAX_BADGE_IMPORT_BYTES,
  isRecord,
  readFilter,
  readGroup,
  sameUrl,
  normalizeBadgeRules,
  FILTER_DEFAULTS,
  encodeBadgeRules,
  type StreamBadgeFilter,
  type StreamBadgeGroup,
  type StreamBadgeImport,
  type StreamBadgeRules,
} from "./stream-badge-rules.js";

export {
  STREAM_BADGE_FEATURE,
  STREAM_BADGE_RULES_KEY,
  STREAM_BADGE_IMPORT_LIMIT,
  STREAM_BADGE_IMPORT_MAX_STORED_BYTES,
  MAX_BADGE_FILTERS,
  MAX_BADGE_PATTERN_LENGTH,
  MAX_BADGE_IMPORT_BYTES,
  EMPTY_BADGE_RULES,
  normalizeBadgeRules,
  readBadgeRules,
  encodeBadgeRules,
  withBadgeRules,
  type StreamBadgeFilter,
  type StreamBadgeGroup,
  type StreamBadgeImport,
  type StreamBadgeRules,
} from "./stream-badge-rules.js";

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
  if (isReservedBadgePackUrl(sourceUrl)) {
    return { ok: false, error: "Addresses starting with fetch:// are kept for the badges made here." };
  }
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

// ─── Badges made on the website (#1037) ───
//
// A pack like any other, kept under a reserved address no download can use,
// so the TV stores, syncs and applies it with no change: it counts towards
// the three packs and only applies while it is the one in use.

/** The address of the pack of badges made on the website. */
export const CUSTOM_BADGE_PACK_URL = "fetch://custom";

/** Whether an address is one the website keeps for itself (`fetch://…`), which an import may not use. */
export const isReservedBadgePackUrl = (sourceUrl: string): boolean => /^fetch:\/\//i.test(sourceUrl.trim());

export const isCustomBadgePack = (pack: Pick<StreamBadgeImport, "sourceUrl">): boolean =>
  sameUrl(pack.sourceUrl, CUSTOM_BADGE_PACK_URL);

export const customBadgePack = (rules: StreamBadgeRules): StreamBadgeImport | null =>
  rules.imports.find(isCustomBadgePack) ?? null;

/** What the badge form edits. Blank colours and picture are left out, as the TV reads them. */
export type BadgeFilterInput = {
  name: string;
  pattern: string;
  imageURL?: string;
  /** `#rrggbb`; blank for no fill. */
  tagColor?: string;
  textColor?: string;
  /** An existing group of the custom pack, or blank for none. */
  groupId?: string;
  /** A group to create and put the badge in, instead of `groupId`. */
  newGroupName?: string;
};

export type BadgeEdit = { ok: true; rules: StreamBadgeRules } | { ok: false; error: string };

/**
 * Why a badge can't be saved, or null: it needs a name and a pattern the TV
 * compiles (RE2, at most `MAX_BADGE_PATTERN_LENGTH` characters), and colours
 * the TV reads.
 */
export const badgeFilterError = (input: BadgeFilterInput): string | null => {
  if (input.name.trim() === "") return "Give the badge a name.";
  const pattern = input.pattern.trim();
  if (pattern === "") return "Give the badge a pattern to match.";
  if (pattern.length > MAX_BADGE_PATTERN_LENGTH) return `The pattern is too long (the most is ${MAX_BADGE_PATTERN_LENGTH} characters).`;
  try {
    RE2JS.compile(pattern);
  } catch (error) {
    const detail = error instanceof Error && error.message ? `: ${error.message}` : "";
    return `The TV can't use that pattern${detail}.`;
  }
  for (const [label, value] of [
    ["tag", input.tagColor],
    ["text", input.textColor],
  ] as const) {
    if (value && value.trim() !== "" && badgeColor(value) === null) return `The ${label} colour isn't a colour the TV reads (#rrggbb).`;
  }
  return null;
};

/** The first `<prefix>N` not taken by `taken`. */
const freshId = (prefix: string, taken: Iterable<string>): string => {
  const used = new Set(taken);
  for (let n = 1; ; n++) {
    const candidate = `${prefix}${n}`;
    if (!used.has(candidate)) return candidate;
  }
};

const LIMIT_MESSAGE = `The TV keeps ${STREAM_BADGE_IMPORT_LIMIT} packs. Delete one first.`;

/** `rules` with the custom pack replaced by `pack` (added if missing), unless it would be too big to sync. */
const withCustomPack = (rules: StreamBadgeRules, pack: StreamBadgeImport): BadgeEdit => {
  const bytes = storedBadgePackBytes(pack);
  if (bytes > STREAM_BADGE_IMPORT_MAX_STORED_BYTES) {
    return { ok: false, error: `Your badges are too many to sync (${Math.floor(bytes / 1024)} KB; the most is ${STREAM_BADGE_IMPORT_MAX_STORED_BYTES / 1024} KB).` };
  }
  const exists = rules.imports.some(isCustomBadgePack);
  if (!exists && isBadgePackLimitReached(rules, CUSTOM_BADGE_PACK_URL)) return { ok: false, error: LIMIT_MESSAGE };
  const imports = exists
    ? rules.imports.map((other) => (isCustomBadgePack(other) ? { ...pack, isActive: other.isActive } : other))
    : // A new custom pack waits to be put in use, unless it is the only one.
      [...rules.imports, { ...pack, isActive: rules.imports.length === 0 }];
  return { ok: true, rules: normalizeBadgeRules({ imports }) };
};

const emptyCustomPack = (): StreamBadgeImport => ({ sourceUrl: CUSTOM_BADGE_PACK_URL, filters: [], groups: [], isActive: false });

/** The custom pack with a group called `name`, and that group's id: an existing group of that name is reused. */
const packWithGroup = (pack: StreamBadgeImport, name: string): { pack: StreamBadgeImport; groupId: string } => {
  const trimmed = name.trim();
  const existing = pack.groups.find((group) => group.name.trim().toLowerCase() === trimmed.toLowerCase());
  if (existing) return { pack, groupId: existing.id };
  const group: StreamBadgeGroup = { id: freshId("custom-group-", pack.groups.map((g) => g.id)), name: trimmed, color: "", isExpanded: true };
  return { pack: { ...pack, groups: [...pack.groups, group] }, groupId: group.id };
};

/** A filter from the form's fields, over `base` (an existing badge, for an edit). */
const filterFrom = (input: BadgeFilterInput, base: StreamBadgeFilter, groupId: string): StreamBadgeFilter => {
  const tagColor = input.tagColor?.trim() ?? "";
  return {
    ...base,
    groupId,
    name: input.name.trim(),
    pattern: input.pattern.trim(),
    imageURL: input.imageURL?.trim() ?? "",
    tagColor,
    // A tag colour is a filled chip; none leaves the style as it was (an outline, or the pack's own).
    tagStyle: tagColor !== "" ? "filled" : base.tagStyle.toLowerCase() === "filled" ? "" : base.tagStyle,
    textColor: input.textColor?.trim() ?? "",
  };
};

const resolveGroup = (pack: StreamBadgeImport, input: BadgeFilterInput): { pack: StreamBadgeImport; groupId: string } => {
  if (input.newGroupName && input.newGroupName.trim() !== "") return packWithGroup(pack, input.newGroupName);
  const groupId = input.groupId ?? "";
  return { pack, groupId: pack.groups.some((group) => group.id === groupId) ? groupId : "" };
};

/**
 * `rules` with a badge added to the custom pack, which is created on first
 * use (and counts towards the three packs like any other).
 */
export const addBadgeFilter = (rules: StreamBadgeRules, input: BadgeFilterInput): BadgeEdit => {
  const error = badgeFilterError(input);
  if (error) return { ok: false, error };
  const current = customBadgePack(rules) ?? emptyCustomPack();
  if (current.filters.length >= MAX_BADGE_FILTERS) return { ok: false, error: `The TV takes at most ${MAX_BADGE_FILTERS} badges in a pack.` };
  const { pack, groupId } = resolveGroup(current, input);
  const id = freshId("custom-", pack.filters.map((f) => f.id));
  const filter = filterFrom(input, { ...FILTER_DEFAULTS, id }, groupId);
  return withCustomPack(rules, { ...pack, filters: [...pack.filters, filter] });
};

/** `rules` with the custom pack's badge `id` changed; its on/off switch stays as it was. */
export const updateBadgeFilter = (rules: StreamBadgeRules, id: string, input: BadgeFilterInput): BadgeEdit => {
  const error = badgeFilterError(input);
  if (error) return { ok: false, error };
  const current = customBadgePack(rules);
  const existing = current?.filters.find((filter) => filter.id === id);
  if (!current || !existing) return { ok: false, error: "That badge is no longer there." };
  const { pack, groupId } = resolveGroup(current, input);
  const filters = pack.filters.map((filter) => (filter.id === id ? filterFrom(input, filter, groupId) : filter));
  return withCustomPack(rules, { ...pack, filters });
};

/** `rules` without the custom pack's badge `id`. The last badge takes the pack with it, as the TV keeps no empty pack. */
export const removeBadgeFilter = (rules: StreamBadgeRules, id: string): StreamBadgeRules => {
  const current = customBadgePack(rules);
  if (!current) return normalizeBadgeRules(rules);
  const filters = current.filters.filter((filter) => filter.id !== id);
  const used = new Set(filters.map((filter) => filter.groupId));
  // Groups no badge is left in go too.
  const groups = current.groups.filter((group) => used.has(group.id));
  return normalizeBadgeRules({
    imports: rules.imports.map((pack) => (isCustomBadgePack(pack) ? { ...pack, filters, groups } : pack)),
  });
};

/**
 * `rules` with a group called `name` in the custom pack (an existing one of
 * that name is reused), and its id. The pack has to exist: the TV keeps no
 * pack without badges, so a group for a first badge comes with
 * `addBadgeFilter`'s `newGroupName`.
 */
export const addBadgeGroup = (
  rules: StreamBadgeRules,
  name: string
): { ok: true; rules: StreamBadgeRules; groupId: string } | { ok: false; error: string } => {
  if (name.trim() === "") return { ok: false, error: "Give the group a name." };
  const current = customBadgePack(rules);
  if (!current) return { ok: false, error: "Add a badge first." };
  const { pack, groupId } = packWithGroup(current, name);
  const result = withCustomPack(rules, pack);
  return result.ok ? { ...result, groupId } : result;
};

/**
 * `rules` with the custom pack started from a copy of the pack at
 * `sourceUrl`: its badges and groups, each badge with an id of its own so it
 * can be edited here. Only while there is no custom pack yet.
 */
export const copyBadgePackToCustom = (rules: StreamBadgeRules, sourceUrl: string): BadgeEdit => {
  if (customBadgePack(rules)) return { ok: false, error: "You already have badges of your own. Delete them first to start from a copy." };
  const source = rules.imports.find((pack) => sameUrl(pack.sourceUrl, sourceUrl));
  if (!source) return { ok: false, error: "That pack is no longer there." };
  const taken: string[] = [];
  const filters = source.filters.map((filter) => {
    const id = filter.id.trim() !== "" && !taken.includes(filter.id) ? filter.id : freshId("custom-", [...taken, ...source.filters.map((f) => f.id)]);
    taken.push(id);
    return { ...filter, id };
  });
  return withCustomPack(rules, { sourceUrl: CUSTOM_BADGE_PACK_URL, filters, groups: source.groups, isActive: false });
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
