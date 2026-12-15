/**
 * A recursive three-way merge of two JSON values that both started from
 * `base`, for settings whose value is a whole JSON document — stream ranking
 * rules and stream badge packs — which would otherwise go whole to one side.
 *
 * A port of the TV's `JsonThreeWayMerge`
 * (shared/src/commonMain/kotlin/com/fetch/tv/core/util/JsonThreeWayMerge.kt), so a
 * conflict is settled the same way wherever it is met, with one addition: a
 * field both sides changed to different values goes to `prefer` (the TV always
 * keeps its own) and its path is reported, so the website can say so.
 *
 * Field by field: a field only one side changed takes that side's value; both
 * changed it to the same value, that value; both changed it differently,
 * objects merge again one level down and arrays as sets — what a side added
 * stays, what it removed goes, elements matched by value (primitives) or by
 * `id`, else `sourceUrl`, else name and pattern (objects); an element one side removed while the
 * other changed it is kept. An absent field next to an array reads as an
 * empty one, which is what a serializer that leaves out defaults means.
 */

type Json = unknown;
type JsonObject = Record<string, Json>;

/** Deep equality, object keys in any order (`merge.ts`'s `sameValue`, kept here to avoid an import cycle). */
const canonical = (value: Json): string | undefined =>
  JSON.stringify(value, (_key, val: unknown) =>
    val && typeof val === "object" && !Array.isArray(val)
      ? Object.fromEntries(Object.entries(val as Record<string, unknown>).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0)))
      : val
  );
const sameValue = (a: Json, b: Json): boolean => canonical(a) === canonical(b);

const isObject = (value: Json): value is JsonObject => typeof value === "object" && value !== null && !Array.isArray(value);

export type JsonMergeResult = { merged: Json; conflicts: string[] };

export function mergeJson(base: Json, mine: Json, theirs: Json, prefer: "mine" | "theirs" = "theirs"): JsonMergeResult {
  const conflicts: string[] = [];
  const merged = merge(base, mine, theirs, prefer, "", conflicts);
  return { merged, conflicts };
}

function merge(base: Json, mine: Json, theirs: Json, prefer: "mine" | "theirs", path: string, conflicts: string[]): Json {
  if (sameValue(mine, theirs)) return mine;
  if (sameValue(mine, base)) return theirs;
  if (sameValue(theirs, base)) return mine;
  if (isObject(mine) && isObject(theirs)) return mergeObjects(isObject(base) ? base : undefined, mine, theirs, prefer, path, conflicts);
  if (Array.isArray(mine) && Array.isArray(theirs)) {
    const arrays = mergeArrays(Array.isArray(base) ? base : [], mine, theirs, prefer, path, conflicts);
    if (arrays !== null) return arrays;
  }
  conflicts.push(path || "(whole value)");
  return prefer === "mine" ? mine : theirs;
}

function mergeObjects(
  base: JsonObject | undefined,
  mine: JsonObject,
  theirs: JsonObject,
  prefer: "mine" | "theirs",
  path: string,
  conflicts: string[]
): JsonObject {
  const keys = new Set([...Object.keys(theirs), ...Object.keys(mine), ...Object.keys(base ?? {})]);
  const merged: JsonObject = {};
  for (const key of keys) {
    let b = base && Object.hasOwn(base, key) ? base[key] : undefined;
    let m = Object.hasOwn(mine, key) ? mine[key] : undefined;
    let t = Object.hasOwn(theirs, key) ? theirs[key] : undefined;
    if (Array.isArray(b) || Array.isArray(m) || Array.isArray(t)) {
      b ??= [];
      m ??= [];
      t ??= [];
    }
    const value = merge(b, m, t, prefer, path ? `${path}.${key}` : key, conflicts);
    if (value !== undefined) merged[key] = value;
  }
  return merged;
}

const ID_FIELDS = ["id", "sourceUrl"] as const;

function keyFunction(elements: Json[]): ((element: Json) => string) | null {
  if (elements.every((element) => element === null || typeof element !== "object")) return (element) => JSON.stringify(element);
  if (!elements.every(isObject)) return null;
  for (const field of ID_FIELDS) {
    const usable = elements.every((element) => {
      const value = (element as JsonObject)[field];
      return typeof value === "string" && value.trim() !== "";
    });
    if (usable) {
      // Addresses match the way badge packs match them: trimmed, any case.
      return field === "sourceUrl"
        ? (element) => ((element as JsonObject)[field] as string).trim().toLowerCase()
        : (element) => (element as JsonObject)[field] as string;
    }
  }
  // Badges a pack gave no ids: told apart by name and pattern, which a switch
  // doesn't change (two alike settle the whole array, as `byKey` finds).
  if (elements.every((element) => typeof (element as JsonObject).name === "string" && typeof (element as JsonObject).pattern === "string")) {
    return (element) => `${(element as JsonObject).name as string}\u0000${(element as JsonObject).pattern as string}`;
  }
  return null;
}

function byKey(array: Json[], keyOf: (element: Json) => string): Map<string, Json> | null {
  const map = new Map<string, Json>();
  for (const element of array) {
    const key = keyOf(element);
    if (map.has(key)) return null;
    map.set(key, element);
  }
  return map;
}

/** Whether the elements `side` shares with `base` are in a different order there. */
function reordered(side: string[], base: string[]): boolean {
  const baseSet = new Set(base);
  const sideSet = new Set(side);
  const a = side.filter((key) => baseSet.has(key));
  const b = base.filter((key) => sideSet.has(key));
  return a.length !== b.length || a.some((key, index) => key !== b[index]);
}

/** Null when the elements can't be matched up, so the caller settles the whole array. */
function mergeArrays(
  base: Json[],
  mine: Json[],
  theirs: Json[],
  prefer: "mine" | "theirs",
  path: string,
  conflicts: string[]
): Json[] | null {
  const keyOf = keyFunction([...base, ...mine, ...theirs]);
  if (!keyOf) return null;
  const baseByKey = byKey(base, keyOf);
  const mineByKey = byKey(mine, keyOf);
  const theirsByKey = byKey(theirs, keyOf);
  if (!baseByKey || !mineByKey || !theirsByKey) return null;

  const kept = new Set<string>();
  for (const key of [...mineByKey.keys(), ...theirsByKey.keys()]) {
    const inBase = baseByKey.has(key);
    const inMine = mineByKey.has(key);
    const inTheirs = theirsByKey.has(key);
    let keep: boolean;
    if (inMine && inTheirs) keep = true;
    else if (inMine) keep = !inBase || !sameValue(mineByKey.get(key), baseByKey.get(key)); // they removed it
    else keep = !inBase || !sameValue(theirsByKey.get(key), baseByKey.get(key)); // I removed it
    if (keep) kept.add(key);
  }

  const mineOrder = [...mineByKey.keys()];
  const theirsOrder = [...theirsByKey.keys()];
  const baseOrder = [...baseByKey.keys()];
  const [primary, secondary] =
    reordered(mineOrder, baseOrder) && !reordered(theirsOrder, baseOrder) ? [mineOrder, theirsOrder] : [theirsOrder, mineOrder];
  const order = primary.filter((key) => kept.has(key));
  secondary.forEach((key, index) => {
    if (!kept.has(key) || order.includes(key)) return;
    let after: string | undefined;
    for (let i = index - 1; i >= 0; i--) {
      if (order.includes(secondary[i]!)) {
        after = secondary[i];
        break;
      }
    }
    order.splice(after === undefined ? 0 : order.indexOf(after) + 1, 0, key);
  });

  return order
    .map((key) => {
      // Kept although one side removed it: the other side changed it, so its copy stands.
      if (!mineByKey.has(key)) return theirsByKey.get(key);
      if (!theirsByKey.has(key)) return mineByKey.get(key);
      return merge(baseByKey.get(key), mineByKey.get(key), theirsByKey.get(key), prefer, `${path}[${key}]`, conflicts);
    })
    .filter((value) => value !== undefined);
}
