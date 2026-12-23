/**
 * Three-way merges for the documents the TV and the website both edit: TV
 * settings, the Home layout and Home folders.
 *
 * Each document is versioned as a whole, and the TV saves it 1.5 s after any
 * change (its episode queue and hidden titles live in the same document as its
 * settings), so a save from here often meets a 412 while someone is watching.
 * Rather than drop the edits, the website reloads the document, puts back the
 * keys this person changed since they loaded it — `base` — and saves again.
 * Only a key that changed on both sides, to different values, is a conflict;
 * the TV does the same key-by-key merge on its side
 * (`FetchWebsiteTvMappings.kt`).
 *
 * Every merge here is pure: `prefer` picks the side a conflicting key takes,
 * "theirs" (what is stored now) or "mine" (this person's edit), and the
 * conflicts come back as short labels to show them, each with a stable
 * identity (`conflictIds`) to tell whether a conflict is one already shown.
 */

import {
  HERO_CATALOG_KEYS_KEY,
  LAYOUT_FEATURE,
  MDBLIST_FEATURE,
  PINNED_CATALOG_KEYS_KEY,
  PLAYER_FEATURE,
  RANKING_RULES_KEY,
  STREAM_BADGE_FEATURE,
  mdbListSettingLabel,
  TV_SETTING_GROUPS,
  type TvSettingsDocument,
} from "@fetch/shared/tv-settings";
import { STREAM_BADGE_IMPORT_LIMIT, STREAM_BADGE_RULES_KEY, encodeBadgeRules, readBadgeRules } from "@fetch/shared/stream-badge-rules";
import type { Collection, HomeRow } from "../../api";
import { mergeJson } from "./jsonMerge";

export type MergePrefer = "mine" | "theirs";
export type MergeResult<T> = {
  merged: T;
  /** What to show for each conflict. */
  conflicts: string[];
  /**
   * The same conflicts, one stable identity each (same order), for telling a
   * new conflict from one already shown. A label can't do that: two different
   * conflicts may read alike, as two badge packs whose addresses differ only
   * in a hidden query can (#1229). Absent: the labels are the identities.
   */
  conflictIds?: string[];
};

/** The identities of `result`'s conflicts: see `MergeResult.conflictIds`. */
export const conflictIdsOf = (result: MergeResult<unknown>): string[] => result.conflictIds ?? result.conflicts;

/** JSON with object keys sorted, so two equal values compare equal whatever order their keys were written in. */
const canonical = (value: unknown): string | undefined =>
  JSON.stringify(value, (_key, val: unknown) =>
    val && typeof val === "object" && !Array.isArray(val)
      ? Object.fromEntries(Object.entries(val as Record<string, unknown>).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)))
      : val
  );

/** Deep equality for JSON values; `undefined` stands for "absent". */
export const sameValue = (a: unknown, b: unknown): boolean => canonical(a) === canonical(b);

const read = (record: Record<string, unknown>, key: string): unknown => (Object.hasOwn(record, key) ? record[key] : undefined);

/**
 * The key-level merge every document below is flattened into. A key absent
 * from a record is "not set"; removing one is a change like any other.
 *
 * Starts from `theirs` and puts back each key `mine` changed from `base`. A key
 * `theirs` also changed, to something else, is a conflict: it takes `prefer`'s
 * value and is listed.
 */
export function mergeKeys(
  base: Record<string, unknown>,
  mine: Record<string, unknown>,
  theirs: Record<string, unknown>,
  prefer: MergePrefer = "theirs"
): { merged: Record<string, unknown>; conflicts: string[] } {
  const merged: Record<string, unknown> = { ...theirs };
  const conflicts: string[] = [];
  const put = (key: string, value: unknown) => {
    if (value === undefined) delete merged[key];
    else merged[key] = value;
  };
  for (const key of new Set([...Object.keys(base), ...Object.keys(mine)])) {
    const b = read(base, key);
    const m = read(mine, key);
    const t = read(theirs, key);
    if (sameValue(m, b)) continue; // Not mine to change: whatever is stored stands.
    if (sameValue(t, b) || sameValue(t, m)) {
      put(key, m);
      continue;
    }
    conflicts.push(key);
    if (prefer === "mine") put(key, m);
  }
  return { merged, conflicts };
}

/**
 * The order of `keep` (the items the merged document holds), from three
 * orders of item keys. A side "moved" items when the items it shares with the
 * other two sit in a different order than in `base`; items only one side has
 * (added, or removed by the other) don't count as moving. If both moved, to
 * different orders, that's a conflict and `prefer` wins. Items the winning
 * order lacks go in after the item they follow in the other one.
 */
export function mergeOrder(
  base: string[],
  mine: string[],
  theirs: string[],
  keep: string[],
  prefer: MergePrefer = "theirs"
): { order: string[]; conflict: boolean } {
  const inAll = new Set(base.filter((key) => mine.includes(key) && theirs.includes(key)));
  const shared = (order: string[]) => order.filter((key) => inAll.has(key));
  const mineMoved = !sameValue(shared(mine), shared(base));
  const theirsMoved = !sameValue(shared(theirs), shared(base));
  const conflict = mineMoved && theirsMoved && !sameValue(shared(mine), shared(theirs));
  const useMine = conflict ? prefer === "mine" : mineMoved;
  const [primary, secondary] = useMine ? [mine, theirs] : [theirs, mine];

  const wanted = new Set(keep);
  const order = primary.filter((key) => wanted.has(key));
  const placed = new Set(order);
  const insertAfterPredecessor = (from: string[], key: string) => {
    const at = from.indexOf(key);
    for (let i = at - 1; i >= 0; i--) {
      const index = order.indexOf(from[i]!);
      if (index >= 0) {
        order.splice(index + 1, 0, key);
        return;
      }
    }
    order.splice(at < 0 ? order.length : 0, 0, key);
  };
  for (const from of [secondary, keep]) {
    for (const key of from) {
      if (!wanted.has(key) || placed.has(key)) continue;
      insertAfterPredecessor(from, key);
      placed.add(key);
    }
  }
  return { order, conflict };
}

// ─── TV settings ───

const SEP = "\u0000";
const FEATURE = `f${SEP}`;
const TOP = `t${SEP}`;

const flattenTvSettings = (document: TvSettingsDocument): Record<string, unknown> => {
  const keys: Record<string, unknown> = {};
  for (const [name, value] of Object.entries(document)) {
    if (name === "features" && value && typeof value === "object" && !Array.isArray(value)) {
      for (const [feature, prefs] of Object.entries(value as Record<string, unknown>)) {
        if (!prefs || typeof prefs !== "object" || Array.isArray(prefs)) {
          keys[`${FEATURE}${feature}`] = prefs;
          continue;
        }
        for (const [key, pref] of Object.entries(prefs as Record<string, unknown>)) {
          keys[`${FEATURE}${feature}${SEP}${key}`] = pref;
        }
      }
    } else {
      keys[`${TOP}${name}`] = value;
    }
  }
  return keys;
};

const unflattenTvSettings = (keys: Record<string, unknown>, theirs: TvSettingsDocument): TvSettingsDocument => {
  const document: TvSettingsDocument = {};
  // A feature stored with no keys yet stays, as it was stored.
  const features: Record<string, Record<string, unknown>> = {};
  const theirsFeatures = theirs.features;
  if (theirsFeatures && typeof theirsFeatures === "object") {
    for (const [feature, prefs] of Object.entries(theirsFeatures)) {
      if (prefs && typeof prefs === "object" && !Array.isArray(prefs) && Object.keys(prefs).length === 0) features[feature] = {};
    }
  }
  let hasFeatures = theirsFeatures !== undefined;
  for (const [flat, value] of Object.entries(keys)) {
    if (flat.startsWith(TOP)) {
      document[flat.slice(TOP.length)] = value;
      continue;
    }
    hasFeatures = true;
    const [feature, key] = flat.slice(FEATURE.length).split(SEP) as [string, string | undefined];
    if (key === undefined) {
      (features as Record<string, unknown>)[feature] = value;
      continue;
    }
    (features[feature] ??= {})[key] = value;
  }
  if (hasFeatures) document.features = features as NonNullable<TvSettingsDocument["features"]>;
  return document;
};

const TV_FIELD_LABELS = new Map<string, string>(
  TV_SETTING_GROUPS.flatMap((group) => group.fields.map((field) => [`${field.feature}${SEP}${field.key}`, field.label] as const))
);

const tvSettingLabel = (flat: string): string => {
  if (flat.startsWith(TOP)) return flat.slice(TOP.length);
  const path = flat.slice(FEATURE.length);
  if (path.endsWith(`${SEP}${RANKING_RULES_KEY}`)) return "Best match ranking";
  if (path.endsWith(`${SEP}${STREAM_BADGE_RULES_KEY}`)) return "Stream badges";
  if (path === `${LAYOUT_FEATURE}${SEP}${HERO_CATALOG_KEYS_KEY}`) return "Catalogs in the hero";
  if (path === `${LAYOUT_FEATURE}${SEP}${PINNED_CATALOG_KEYS_KEY}`) return "Rows pinned to the top";
  if (path.startsWith(`${MDBLIST_FEATURE}${SEP}`)) {
    const label = mdbListSettingLabel(path.slice(MDBLIST_FEATURE.length + SEP.length));
    if (label) return label;
  }
  return TV_FIELD_LABELS.get(path) ?? path.split(SEP).join(".");
};

/**
 * The settings whose value is a whole JSON document, merged field by field as
 * the TV merges them (`FetchWebsiteTvMappings.kt`) rather than as one key, so
 * a ranking change here and a badge pack switched on the TV both survive.
 * Absent means the TV's defaults: no packs, default rules.
 */
type JsonValuedKey = {
  flat: string;
  label: string;
  /**
   * The merged document as it should be stored: undefined for "no key", and
   * whether something had to be left out to keep it within the TV's rules.
   */
  finish: (merged: unknown) => { value: string | undefined; dropped: string[] };
};

const JSON_VALUED_KEYS: JsonValuedKey[] = [
  {
    flat: `${FEATURE}${PLAYER_FEATURE}${SEP}${RANKING_RULES_KEY}`,
    label: "Best match ranking",
    finish: (merged) => ({ value: merged === undefined ? undefined : JSON.stringify(merged), dropped: [] }),
  },
  {
    flat: `${FEATURE}${STREAM_BADGE_FEATURE}${SEP}${STREAM_BADGE_RULES_KEY}`,
    label: "Stream badges",
    // Packs added on two devices can merge into more than the TV keeps, or two
    // in use: normalized as the TV and `readBadgeRules` do, and said so when a
    // pack had to go, so it can be added again.
    finish: (merged) => {
      const imports = (merged as { imports?: unknown } | undefined)?.imports;
      const before = Array.isArray(imports)
        ? imports.map((pack) => String((pack as { sourceUrl?: unknown } | null)?.sourceUrl ?? "").trim()).filter(Boolean)
        : [];
      const rules = readBadgeRules({
        features: { [STREAM_BADGE_FEATURE]: { [STREAM_BADGE_RULES_KEY]: { type: "string", value: JSON.stringify(merged ?? {}) } } },
      });
      const kept = new Set(rules.imports.map((pack) => pack.sourceUrl.toLowerCase()));
      return {
        value: rules.imports.length === 0 ? undefined : encodeBadgeRules(rules),
        dropped: [...new Set(before.filter((url) => !kept.has(url.toLowerCase())))],
      };
    },
  },
];

/** FNV-1a of `text`, as eight hex digits: two addresses sharing one is a one-in-four-billion chance. */
const shortHash = (text: string): string => {
  let hash = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193) >>> 0;
  }
  return hash.toString(16).padStart(8, "0");
};

/** A badge pack as people know it: its address without the scheme, or "Pasted pack N". */
export const packName = (sourceUrl: string): string => {
  const pasted = /^pasted:pack-(\d+)$/.exec(sourceUrl);
  if (pasted) return `Pasted pack ${pasted[1]}`;
  try {
    const url = new URL(sourceUrl);
    const name = `${url.host}${url.pathname === "/" ? "" : url.pathname}`;
    // A query can hold a token, so it isn't shown; packs that differ only there
    // still get different names, from a short hash of the whole address.
    return url.search ? `${name} #${shortHash(sourceUrl)}` : name;
  } catch {
    return sourceUrl;
  }
};

/** A stored string preference's JSON object, `{}` when absent, or null when it is something else. */
const jsonPref = (pref: unknown): Record<string, unknown> | null => {
  if (pref === undefined) return {};
  if (!pref || typeof pref !== "object" || (pref as { type?: unknown }).type !== "string") return null;
  const value = (pref as { value?: unknown }).value;
  if (typeof value !== "string") return null;
  try {
    const parsed: unknown = JSON.parse(value);
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : null;
  } catch {
    return null;
  }
};

/** TV settings, merged key by key within each feature, as the TV merges them. */
export function mergeTvSettings(
  base: TvSettingsDocument,
  mine: TvSettingsDocument,
  theirs: TvSettingsDocument,
  prefer: MergePrefer = "theirs"
): MergeResult<TvSettingsDocument> {
  const flatBase = flattenTvSettings(base);
  const flatMine = flattenTvSettings(mine);
  const flatTheirs = flattenTvSettings(theirs);
  const fieldConflicts: { id: string; label: string }[] = [];
  for (const { flat, label, finish } of JSON_VALUED_KEYS) {
    const b = read(flatBase, flat);
    const m = read(flatMine, flat);
    const t = read(flatTheirs, flat);
    if (sameValue(m, t) || sameValue(m, b) || sameValue(t, b)) continue;
    const [jb, jm, jt] = [jsonPref(b), jsonPref(m), jsonPref(t)];
    if (!jb || !jm || !jt) continue; // Not JSON on some side: merged as one key below.
    const { merged, conflicts } = mergeJson(jb, jm, jt, prefer);
    const finished = finish(merged);
    if (conflicts.length > 0) fieldConflicts.push({ id: flat, label });
    // Named, so it can be added again: the TV keeps three packs, and the two
    // sides' additions together went past that whichever side is kept. The
    // label may hide the address's query; the identity is the whole address,
    // so a different pack left out under the same name is still a new conflict.
    for (const url of finished.dropped) {
      fieldConflicts.push({
        id: `${flat}${SEP}dropped${SEP}${url.toLowerCase()}`,
        label: `${label}: “${packName(url)}” left out (the TV keeps ${STREAM_BADGE_IMPORT_LIMIT} packs)`,
      });
    }
    const value = finished.value === undefined ? undefined : { type: "string", value: finished.value };
    // Both sides now agree, so the key-level merge below takes it as is.
    for (const record of [flatMine, flatTheirs]) {
      if (value === undefined) delete record[flat];
      else record[flat] = value;
    }
  }
  const { merged, conflicts } = mergeKeys(flatBase, flatMine, flatTheirs, prefer);
  return {
    merged: unflattenTvSettings(merged, theirs),
    conflicts: [...conflicts.map(tvSettingLabel), ...fieldConflicts.map((conflict) => conflict.label)],
    conflictIds: [...conflicts, ...fieldConflicts.map((conflict) => conflict.id)],
  };
}

// ─── Home layout ───

/**
 * A row's name merges as its rename: a row showing its own name has none, so
 * a reset here and a new catalog name there don't bring the old name back.
 */
const titleOverride = (row: HomeRow): string | undefined =>
  row.defaultTitle !== null && row.title === row.defaultTitle ? undefined : row.title;

const flattenRows = (rows: HomeRow[]): Record<string, unknown> =>
  Object.fromEntries(rows.flatMap((row) => [[`hidden${SEP}${row.key}`, row.hidden], [`title${SEP}${row.key}`, titleOverride(row)]]));

/**
 * The Home layout: whether each row is shown and what it's called merge per
 * row, and the order as one decision. The rows are the ones stored now — the
 * server lists every row the profile's addons and lists provide, so a row
 * that has gone since this person loaded the page goes with it.
 */
export function mergeHomeLayout(
  base: HomeRow[],
  mine: HomeRow[],
  theirs: HomeRow[],
  prefer: MergePrefer = "theirs"
): MergeResult<HomeRow[]> {
  const { merged, conflicts } = mergeKeys(flattenRows(base), flattenRows(mine), flattenRows(theirs), prefer);
  const keys = (rows: HomeRow[]) => rows.map((row) => row.key);
  const { order, conflict } = mergeOrder(keys(base), keys(mine), keys(theirs), keys(theirs), prefer);
  const byKey = new Map(theirs.map((row) => [row.key, row]));
  // A row stored no more is dropped whatever either side did to it, so an edit to it isn't a choice to ask about.
  const kept = conflicts.filter((flat) => byKey.has(flat.split(SEP)[1]!));
  const rows = order.map((key) => {
    const row = byKey.get(key)!;
    const hidden = read(merged, `hidden${SEP}${key}`);
    const title = read(merged, `title${SEP}${key}`);
    return {
      ...row,
      hidden: typeof hidden === "boolean" ? hidden : row.hidden,
      title: typeof title === "string" ? title : (row.defaultTitle ?? row.title),
    };
  });
  const titleOf = (key: string) => byKey.get(key)?.title ?? mine.find((row) => row.key === key)?.title ?? key;
  const labels = [
    ...(conflict ? ["The order of the rows"] : []),
    ...new Set(
      kept.map((flat) => {
        const [what, key] = flat.split(SEP) as [string, string];
        return what === "hidden" ? `Whether ${titleOf(key)} is shown` : `The name of ${titleOf(key)}`;
      })
    ),
  ];
  return { merged: rows, conflicts: labels };
}

// ─── Home folders ───

const flattenCollections = (collections: Collection[]): Record<string, unknown> =>
  Object.fromEntries(collections.map((collection) => [collection.id, collection]));

/**
 * Home folders, merged one folder row at a time: a row added, removed or
 * edited on one side only is taken from that side; one edited on both, or
 * edited on one and removed on the other, is a conflict. The order of the rows
 * is one decision.
 */
export function mergeCollections(
  base: Collection[],
  mine: Collection[],
  theirs: Collection[],
  prefer: MergePrefer = "theirs"
): MergeResult<Collection[]> {
  const { merged, conflicts } = mergeKeys(flattenCollections(base), flattenCollections(mine), flattenCollections(theirs), prefer);
  const ids = (collections: Collection[]) => collections.map((collection) => collection.id);
  const { order, conflict } = mergeOrder(ids(base), ids(mine), ids(theirs), Object.keys(merged), prefer);
  const titleOf = (id: string) => {
    const row = [mine, theirs, base].map((side) => side.find((c) => c.id === id)).find(Boolean);
    return row?.title ? `The folder row "${row.title}"` : "An untitled folder row";
  };
  return {
    merged: order.map((id) => merged[id] as Collection),
    conflicts: [...(conflict ? ["The order of the folder rows"] : []), ...conflicts.map(titleOf)],
  };
}
