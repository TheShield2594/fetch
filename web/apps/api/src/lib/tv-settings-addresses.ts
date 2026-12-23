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
 * covered too.
 */

type JsonObject = Prisma.JsonObject;

/** Imported badge packs are lists of public picture links, which the badges are nothing without. */
const PUBLIC_ADDRESSES = new Set(["stream_badge_rules", "debrid_stream_badge_rules"]);

/**
 * The end of `scheme://`, also as JSON writes it inside a string (`:\/\/`).
 * Only the scheme's last character: matching all of it takes minutes on a long
 * setting without a colon, and the whole server waits.
 */
const ADDRESS = /[a-z0-9+.-]:\\*\/\\*\//i;

const isObject = (value: unknown): value is JsonObject =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const isWithheld = (key: string, value: unknown): boolean =>
  !PUBLIC_ADDRESSES.has(key) && (ADDRESS.test(key) || ADDRESS.test(JSON.stringify(value) ?? ""));

/** The features of `{ features: { <feature>: { <key>: { type, value } } } }`; empty for any other shape. */
const featuresOf = (document: unknown): JsonObject =>
  isObject(document) && isObject(document.features) ? document.features : {};

const withoutAddresses = (object: JsonObject, except?: string): JsonObject =>
  Object.fromEntries(Object.entries(object).filter(([key, value]) => key !== except && !isWithheld(key, value)));

/** `document` without the settings that hold an address. */
export const withoutAddressSettings = (document: Prisma.JsonValue): JsonObject => {
  if (!isObject(document)) return {};
  const shown = withoutAddresses(document, "features");
  if (isObject(document.features)) {
    const features: JsonObject = {};
    for (const [feature, keys] of Object.entries(document.features)) {
      if (isObject(keys)) features[feature] = withoutAddresses(keys);
      else if (!isWithheld(feature, keys)) features[feature] = keys;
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
    if (name !== "features" && !(name in merged) && isWithheld(name, value)) merged[name] = value;
  }
  const features: Record<string, unknown> = { ...featuresOf(sent) };
  let restored = false;
  for (const [feature, keys] of Object.entries(featuresOf(stored))) {
    if (!isObject(keys)) {
      if (!(feature in features) && isWithheld(feature, keys)) {
        features[feature] = keys;
        restored = true;
      }
      continue;
    }
    const own = features[feature];
    if (own !== undefined && !isObject(own)) continue;
    const back = Object.entries(keys).filter(([key, setting]) => !(own && key in own) && isWithheld(key, setting));
    if (back.length === 0) continue;
    features[feature] = { ...own, ...Object.fromEntries(back) };
    restored = true;
  }
  return restored ? { ...merged, features } : merged;
};
