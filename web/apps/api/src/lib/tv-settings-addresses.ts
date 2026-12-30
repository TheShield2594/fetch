import type { Prisma } from "@prisma/client";

/**
 * The addresses in a profile's TV settings, kept from other people.
 *
 * Some settings hold one: Live TV's guide links, its favourite channels and
 * genres (each keyed by the addon's own address), and the custom poster link.
 * An address can carry a login or an API key, so any setting with one in its
 * name or value is left out of what a helper (Ask a helper) is sent, and of a
 * shared setup. The document is the TV app's, not this server's, so the rule
 * looks for addresses rather than naming keys: a setting a newer TV adds is
 * covered too. The few settings that hold a bare key, which an older TV may
 * still have synced, are named, and are kept back the same way.
 */

type JsonObject = Prisma.JsonObject;

/**
 * Imported badge packs are lists of public picture links, which the badges are
 * nothing without. The address a pack came from can hold a login or a key,
 * though, so that one is shortened (`badgePackLabels`).
 */
const BADGE_PACKS = new Set(["stream_badge_rules", "debrid_stream_badge_rules"]);

/**
 * Credentials the TV keeps out of its settings document
 * (`credentialProfileSettingsKeys` in its ProfileSettingsSyncService). A
 * document written by an older TV could still hold one.
 */
const CREDENTIALS: Readonly<Record<string, readonly string[]>> = {
  mdblist_settings: ["mdblist_api_key"],
  animeskip_settings: ["animeskip_client_id"],
};

/**
 * The end of `scheme://`, also as JSON writes it inside a string (`:\/\/`).
 * Only the scheme's last character: matching all of it takes minutes on a long
 * setting without a colon, and the whole server waits.
 */
const ADDRESS = /[a-z0-9+.-]:\\*\/\\*\//i;

const isObject = (value: unknown): value is JsonObject =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const holdsAddress = (key: string, value: unknown): boolean => ADDRESS.test(key) || ADDRESS.test(JSON.stringify(value) ?? "");

type BadgePack = Record<string, unknown> & { sourceUrl: string };

/** The packs in a badge setting (`{ type, value: "<json>" }`), or null when it isn't one this can read. */
const badgePacksOf = (setting: unknown): { rules: Record<string, unknown>; packs: unknown[] } | null => {
  if (!isObject(setting) || typeof setting.value !== "string") return null;
  try {
    const rules = JSON.parse(setting.value) as unknown;
    return isObject(rules) && Array.isArray(rules.imports) ? { rules, packs: rules.imports } : null;
  } catch {
    return null;
  }
};

const isPack = (pack: unknown): pack is BadgePack => isObject(pack) && typeof pack.sourceUrl === "string";

/**
 * Where a pack came from, without the parts that can hold a login or a key.
 * Numbered when something was cut, so two packs from one address stay two.
 */
const packLabel = (sourceUrl: string, index: number): string => {
  let url: URL;
  try {
    url = new URL(sourceUrl);
  } catch {
    return /[@?]/.test(sourceUrl) ? `#hidden-${index + 1}` : sourceUrl;
  }
  return url.username || url.password || url.search ? `${url.origin}${url.pathname}#hidden-${index + 1}` : sourceUrl;
};

/** `setting` with every pack's address passed through `change`. */
const mapPackAddresses = (setting: Prisma.JsonValue, change: (sourceUrl: string, index: number) => string): Prisma.JsonValue => {
  const read = badgePacksOf(setting);
  if (!read) return setting;
  const imports = read.packs.map((pack, index) => (isPack(pack) ? { ...pack, sourceUrl: change(pack.sourceUrl, index) } : pack));
  return { ...(setting as JsonObject), value: JSON.stringify({ ...read.rules, imports }) };
};

/** A helper's badge packs with the addresses they were shown shortened put back in full. */
const restorePackAddresses = (sent: unknown, stored: unknown): unknown => {
  const full = new Map(
    (badgePacksOf(stored)?.packs ?? []).flatMap((pack, index): [string, string][] => {
      if (!isPack(pack)) return [];
      const label = packLabel(pack.sourceUrl, index);
      return label === pack.sourceUrl ? [] : [[label, pack.sourceUrl]];
    })
  );
  return full.size === 0 ? sent : mapPackAddresses(sent as Prisma.JsonValue, (sourceUrl) => full.get(sourceUrl) ?? sourceUrl);
};

/** Whether a setting is left out whole. `feature` is the one it is under, or null at the top. */
const isWithheld = (feature: string | null, key: string, value: unknown): boolean => {
  if (feature !== null && Object.hasOwn(CREDENTIALS, feature) && CREDENTIALS[feature]!.includes(key)) return true;
  // One that can't be read as packs could hold anything, so it is treated like the rest.
  if (BADGE_PACKS.has(key) && badgePacksOf(value)) return false;
  return holdsAddress(key, value);
};

/** The features of `{ features: { <feature>: { <key>: { type, value } } } }`; empty for any other shape. */
const featuresOf = (document: unknown): JsonObject =>
  isObject(document) && isObject(document.features) ? document.features : {};

const withoutAddresses = (feature: string | null, object: JsonObject, except?: string): JsonObject =>
  Object.fromEntries(
    Object.entries(object)
      .filter(([key, value]) => key !== except && !isWithheld(feature, key, value))
      .map(([key, value]) => [key, BADGE_PACKS.has(key) ? mapPackAddresses(value ?? null, packLabel) : value])
  );

/** `document` without the settings that hold an address or a credential. */
export const withoutAddressSettings = (document: Prisma.JsonValue): JsonObject => {
  if (!isObject(document)) return {};
  const shown = withoutAddresses(null, document, "features");
  if (isObject(document.features)) {
    const features: JsonObject = {};
    for (const [feature, keys] of Object.entries(document.features)) {
      if (isObject(keys)) features[feature] = withoutAddresses(feature, keys);
      else if (!isWithheld(null, feature, keys)) features[feature] = keys;
    }
    shown.features = features;
  }
  return shown;
};

/**
 * A helper's save with the settings they weren't shown put back, so saving what
 * they were sent doesn't remove them. One the helper did send (a guide link
 * they typed, or their own from Copy my setup) is theirs to set and stays.
 */
export const keepAddressSettings = (
  sent: Record<string, unknown>,
  stored: Prisma.JsonValue
): Record<string, unknown> => {
  if (!isObject(stored)) return sent;
  const merged: Record<string, unknown> = { ...sent };
  for (const [name, value] of Object.entries(stored)) {
    if (name !== "features" && !(name in merged) && isWithheld(null, name, value)) merged[name] = value;
  }
  const features: Record<string, unknown> = { ...featuresOf(sent) };
  let restored = false;
  for (const [feature, keys] of Object.entries(featuresOf(stored))) {
    if (!isObject(keys)) {
      if (!(feature in features) && isWithheld(null, feature, keys)) {
        features[feature] = keys;
        restored = true;
      }
      continue;
    }
    const own = features[feature];
    if (own !== undefined && !isObject(own)) continue;
    const back = Object.entries(keys).flatMap(([key, setting]): [string, unknown][] => {
      if (!(own && key in own)) return isWithheld(feature, key, setting) ? [[key, setting]] : [];
      return BADGE_PACKS.has(key) ? [[key, restorePackAddresses(own[key], setting)]] : [];
    });
    if (back.length === 0) continue;
    features[feature] = { ...own, ...Object.fromEntries(back) };
    restored = true;
  }
  return restored ? { ...merged, features } : merged;
};
