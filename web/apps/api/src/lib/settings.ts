import { readKv, writeKv } from "./kv.js";
import { type IntegrationOwner, LEGACY_OWNER, ownerKvKey } from "./owner-keys.js";

export const LANGUAGE_KV_KEY = "settings:language";
export const REGION_KV_KEY = "settings:region";
export const SPOILER_PROTECTION_KV_KEY = "settings:spoilerProtection";
/** The streaming services Discover gives a rail each (#1298): a JSON array of `STREAMING_PROVIDERS` keys. */
export const STREAMING_PROVIDERS_KV_KEY = "settings:streamingProviders";
/** How many services Discover gives a rail to. */
export const MAX_DISCOVER_PROVIDERS = 3;

// The metadata language is the install's: titles and descriptions are fetched
// once and shared by every account, so there is one language they are in.
export const getLanguageSetting = async (): Promise<string> => (await readKv(LANGUAGE_KV_KEY)) ?? "en-US";

// Region and spoiler protection are each account's own. An account that has
// never set one gets the install's value, the one set before accounts
// existed, and then the built-in default.
const readAccountPreference = async (key: string, owner: IntegrationOwner | undefined): Promise<string | null> =>
  (owner && owner !== LEGACY_OWNER ? await readKv(ownerKvKey(key, owner)) : null) ?? (await readKv(key));

export const getRegionSetting = async (owner?: IntegrationOwner): Promise<string> =>
  (await readAccountPreference(REGION_KV_KEY, owner)) ?? "US";

export const getSpoilerProtection = async (owner?: IntegrationOwner): Promise<boolean> =>
  (await readAccountPreference(SPOILER_PROTECTION_KV_KEY, owner)) === "true";

// None until the account picks some. A stored value that isn't a list of
// strings reads as none rather than failing the preferences.
export const getStreamingProvidersSetting = async (owner?: IntegrationOwner): Promise<string[]> => {
  const raw = await readAccountPreference(STREAMING_PROVIDERS_KV_KEY, owner);
  if (!raw) return [];
  try {
    const parsed: unknown = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((key): key is string => typeof key === "string") : [];
  } catch {
    return [];
  }
};

// Paired with the getters above rather than left as upserts at the call site,
// so that the write and the cache invalidation it needs cannot drift apart —
// the same argument `lib/secret-store.ts` makes for the credential keys.

export const setLanguageSetting = (language: string): Promise<void> => writeKv(LANGUAGE_KV_KEY, language);

export const setRegionSetting = (region: string, owner: IntegrationOwner): Promise<void> =>
  writeKv(ownerKvKey(REGION_KV_KEY, owner), region);

export const setSpoilerProtection = (enabled: boolean, owner: IntegrationOwner): Promise<void> =>
  writeKv(ownerKvKey(SPOILER_PROTECTION_KV_KEY, owner), String(enabled));

export const setStreamingProvidersSetting = (providers: readonly string[], owner: IntegrationOwner): Promise<void> =>
  writeKv(ownerKvKey(STREAMING_PROVIDERS_KV_KEY, owner), JSON.stringify(providers));
