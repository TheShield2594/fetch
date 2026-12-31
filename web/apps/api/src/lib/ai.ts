import { MetadataType } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { aiRecsCache, aiRecsCacheDeleteForProfiles, watchedImdbIdsCache } from "./cache.js";
import { getTmdb } from "./tmdb-client.js";
import { isTmdbNotConfiguredError } from "./tmdb-errors.js";
import { coalesce } from "./coalesce.js";
import { upsertMetadata } from "./metadata.js";
import { guardedFetch, readBodyText, resolveAiProviderUrl } from "./ssrf.js";
import { readSecretKv } from "./secret-store.js";
import {
  AI_CONFIG_KEY,
  AI_LAST_RECS_GENERATED_AT_KEY,
  type IntegrationOwner,
  LEGACY_OWNER,
  outboundScopeForOwner,
  accountOwnerForProfile,
  accountOfOwner,
  ownerKvKey,
} from "./integration-owner.js";
import { getDefaultProfileId } from "./profile.js";
import type { OutboundScope } from "./ssrf.js";
import type { AiProviderConfig, StremioMetaPreview } from "./types.js";

// Each account sets up its own AI provider. Its config and its generation
// watermark are kept under `ownerKvKey(key, owner)`; see lib/integration-owner.ts.
export { AI_CONFIG_KEY, AI_LAST_RECS_GENERATED_AT_KEY };
export const AI_RECS_TTL_MS = 7 * 24 * 60 * 60 * 1000;
// Floor for a *saved* config's max_tokens. The per-request generation path
// already computes a higher floor scaled to the requested limit, but this
// keeps the persisted value itself from being set low enough to guarantee
// truncation (e.g. the old UI default of 1024).
export const MIN_AI_CONFIG_MAX_TOKENS = 2048;
// Heuristic for the per-request token floor: a base allowance plus a
// per-recommendation cost (title/year/type/reason text + JSON punctuation).
const BASE_TOKENS = 400;
const TOKENS_PER_RECOMMENDATION = 150;

// The whole config is stored as one encrypted blob rather than just its
// Authorization header: the header is the credential, but the URL of a private
// LLM endpoint is worth no more exposure than it needs either, and one blob
// means there is no half-encrypted row to reason about.
export const getAiConfig = async (owner: IntegrationOwner): Promise<AiProviderConfig | null> => {
  const stored = await readSecretKv(ownerKvKey(AI_CONFIG_KEY, owner));
  if (!stored) return null;
  try {
    return JSON.parse(stored) as AiProviderConfig;
  } catch {
    return null;
  }
};

/**
 * Drops the cached recommendations of every profile in `owner`'s account: what
 * changing or removing that account's provider makes stale, and no more.
 */
export const invalidateAiRecsForOwner = async (owner: IntegrationOwner): Promise<void> => {
  const profiles = await prisma.profile.findMany({
    where: { accountId: accountOfOwner(owner) },
    select: { id: true },
  });
  aiRecsCacheDeleteForProfiles(profiles.map((profile) => profile.id));
};

export const isAiConfigured = async (owner: IntegrationOwner): Promise<boolean> => {
  const config = await getAiConfig(owner);
  return !!(config?.url && config?.headers && config?.payload?.model);
};

/**
 * Whether a profile is a kids profile. What a child watches and rates is never
 * sent to an AI provider: everything that would send it asks this first.
 */
export const isKidsProfile = async (profileId: string): Promise<boolean> => {
  const profile = await prisma.profile.findUnique({ where: { id: profileId }, select: { isKidsProfile: true } });
  return profile?.isKidsProfile === true;
};

/** Thrown instead of sending what a profile watches once it has become a kids profile. */
export class KidsProfileError extends Error {
  constructor() {
    super("This is a kids profile, so what it watches isn't sent to an AI provider");
    this.name = "KidsProfileError";
  }
}

/**
 * For `callAiProvider`'s `confirmSend`, wherever the prompt holds what a profile
 * watches: the profile may have become a kids profile while it was being read.
 */
export const refuseKidsProfile = async (profileId: string): Promise<void> => {
  if (await isKidsProfile(profileId)) throw new KidsProfileError();
};

/** Whether a profile gets AI recommendations: its account has a provider, and it isn't a kids profile. */
export const isAiConfiguredForProfile = async (profileId: string): Promise<boolean> => {
  if (await isKidsProfile(profileId)) return false;
  const owner = await accountOwnerForProfile(profileId);
  return owner ? isAiConfigured(owner) : false;
};

/** Every account with an AI provider set up, for the scheduled refresh. */
export const listAiOwners = async (): Promise<IntegrationOwner[]> => {
  const rows = await prisma.kV.findMany({
    where: { OR: [{ key: AI_CONFIG_KEY }, { key: { startsWith: `${AI_CONFIG_KEY}:` } }] },
    select: { key: true },
  });
  return rows.map((row) => (row.key === AI_CONFIG_KEY ? LEGACY_OWNER : row.key.slice(AI_CONFIG_KEY.length + 1)));
};

/** What the redacted config has in place of the stored Authorization header. */
const MASKED_AI_AUTHORIZATION = "Bearer ****";
/** What it has in place of any other stored secret. */
const MASKED_SECRET = "****";

/**
 * Header names whose value is shown as it is. Every other one is masked:
 * providers put keys under names of their own (`x-api-key`, `api-key`,
 * `x-goog-api-key`), and a list of those would always be missing one.
 */
const PLAIN_HEADERS = new Set([
  "accept",
  "anthropic-version",
  "content-type",
  "http-referer",
  "openai-organization",
  "openai-project",
  "user-agent",
  "x-title",
]);
/** Query parameters shown as they are, the same way. */
const PLAIN_QUERY_PARAMS = new Set(["alt", "api-version", "model", "version"]);

const redactHeaders = (headers: Record<string, string>): Record<string, string> =>
  Object.fromEntries(
    Object.entries(headers).map(([name, value]) => {
      const lower = name.toLowerCase();
      if (PLAIN_HEADERS.has(lower)) return [name, value];
      return [name, lower === "authorization" ? MASKED_AI_AUTHORIZATION : MASKED_SECRET];
    })
  );

/** The address with any key in it masked: a query value (`?key=…`) or a user name and password. */
const redactUrl = (raw: string): string => {
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return raw;
  }
  const secretParams = [...new Set(url.searchParams.keys())].filter((name) => !PLAIN_QUERY_PARAMS.has(name.toLowerCase()));
  // As it was typed when there is nothing to hide, not as `URL` would write it.
  if (secretParams.length === 0 && !url.username && !url.password) return raw;
  for (const name of secretParams) url.searchParams.set(name, MASKED_SECRET);
  if (url.username) url.username = MASKED_SECRET;
  if (url.password) url.password = MASKED_SECRET;
  return url.toString();
};

/**
 * The address to use for one the settings page sent back: `redactUrl`'s masks
 * swapped for what is stored. `null` when there is nothing stored to swap in,
 * or it is stored for another server, as for a masked header.
 */
export const restoreMaskedUrl = (raw: string, stored: Pick<AiProviderConfig, "url"> | null): string | null => {
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return raw;
  }
  const isMask = (value: string | null) => value === MASKED_SECRET;
  const maskedParams = [...new Set(url.searchParams.keys())].filter((name) => isMask(url.searchParams.get(name)));
  if (maskedParams.length === 0 && !isMask(url.username) && !isMask(url.password)) return raw;
  if (!stored || originOf(stored.url) !== url.origin) return null;
  // Every masked part back in its place is the stored address itself.
  if (redactUrl(stored.url) === url.toString()) return stored.url;
  const storedUrl = new URL(stored.url);
  for (const name of maskedParams) {
    const kept = storedUrl.searchParams.get(name);
    if (kept === null) return null;
    url.searchParams.set(name, kept);
  }
  if (isMask(url.username)) url.username = storedUrl.username;
  if (isMask(url.password)) url.password = storedUrl.password;
  return url.toString();
};

/** A header value that is the mask (with or without "Bearer"), not a real key. */
export const isMaskedSecret = (value: unknown): boolean =>
  typeof value === "string" && /^(bearer\s+)?\*{3,}$/i.test(value.trim());

const originOf = (url: string): string | null => {
  try {
    return new URL(url).origin;
  } catch {
    return null;
  }
};

/**
 * The settings page gets the config back redacted, so a save or test of it
 * unchanged sends the mask, not the key. Put the stored value back for every
 * masked header. `null` when a header is masked but nothing is stored for it,
 * or when `url` is not on the stored endpoint's origin: a saved key is only
 * ever sent where it was saved for, never to a provider or host it was
 * switched to, so the caller has to ask for one.
 */
export const restoreMaskedHeaders = (
  headers: Record<string, unknown>,
  stored: AiProviderConfig | null,
  url: string
): Record<string, string> | null => {
  const masked = Object.values(headers).some(isMaskedSecret);
  if (masked) {
    const origin = originOf(url);
    if (!stored || !origin || origin !== originOf(stored.url)) return null;
  }
  const storedByName = new Map(
    Object.entries(stored?.headers ?? {}).map(([k, v]) => [k.toLowerCase(), v])
  );
  const out: Record<string, string> = {};
  for (const [name, value] of Object.entries(headers)) {
    if (isMaskedSecret(value)) {
      const kept = storedByName.get(name.toLowerCase());
      if (typeof kept !== "string" || isMaskedSecret(kept)) return null;
      out[name] = kept;
    } else {
      out[name] = String(value);
    }
  }
  return out;
};

/** A provider config as the settings page may see it: every key in it masked. */
export const redactProviderConfig = <T extends { url: string; headers: Record<string, string> }>(config: T): T => ({
  ...config,
  url: redactUrl(config.url),
  headers: redactHeaders(config.headers),
});

export const redactAiConfig = (config: AiProviderConfig): AiProviderConfig => ({
  ...redactProviderConfig(config),
  payload: {
    ...config.payload,
    // Configs saved before MIN_AI_CONFIG_MAX_TOKENS existed may still have a
    // truncation-prone value on disk; reflect the effective (clamped) value
    // here so the settings UI doesn't show a stale number.
    max_tokens:
      typeof config.payload.max_tokens === "number"
        ? Math.max(config.payload.max_tokens, MIN_AI_CONFIG_MAX_TOKENS)
        : config.payload.max_tokens,
  },
});

export const shouldRefreshAiRecs = async (owner: IntegrationOwner): Promise<boolean> => {
  if (!(await isAiConfigured(owner))) return false;

  const lastGenRow = await prisma.kV.findUnique({ where: { key: ownerKvKey(AI_LAST_RECS_GENERATED_AT_KEY, owner) } });
  if (!lastGenRow) return true;

  const lastGen = new Date(lastGenRow.value);
  if (isNaN(lastGen.getTime())) return true;
  const daysSinceLastGen = (Date.now() - lastGen.getTime()) / (1000 * 60 * 60 * 24);
  return daysSinceLastGen >= 7;
};

/** `shouldRefreshAiRecs` for the account a profile is in; never for a kids profile. */
export const shouldRefreshAiRecsForProfile = async (profileId: string): Promise<boolean> => {
  if (await isKidsProfile(profileId)) return false;
  const owner = await accountOwnerForProfile(profileId);
  return owner ? shouldRefreshAiRecs(owner) : false;
};

// Full watch history (not windowed like buildTasteProfile's last-50 events), used
// to exclude already-watched titles from recommendations. Recommendation exclusion
// needs completeness; the taste-profile signals below (genres/ratings/recency) don't.
export const getWatchedImdbIds = async (profileId?: string): Promise<Set<string>> => {
  const cacheKey = profileId ?? "__all__";
  const cached = watchedImdbIdsCache.get(cacheKey);
  if (cached) return cached;

  const [movies, episodes] = await Promise.all([
    prisma.watchEvent.findMany({
      where: { ...(profileId ? { profileId } : undefined), type: "movie" },
      distinct: ["imdbId"],
      select: { imdbId: true },
    }),
    prisma.watchEvent.findMany({
      where: { ...(profileId ? { profileId } : undefined), type: "episode", seriesImdbId: { not: null } },
      distinct: ["seriesImdbId"],
      select: { seriesImdbId: true },
    }),
  ]);
  const ids = new Set([...movies.map((m) => m.imdbId), ...episodes.map((e) => e.seriesImdbId!)]);
  watchedImdbIdsCache.set(cacheKey, ids);
  return ids;
};

export const buildTasteProfile = async (profileId?: string) => {
  // No profile means every profile — the taste profile behind the shared,
  // profile-less recommendation cache. An empty filter rather than
  // `where: undefined`: Prisma reads the two the same way, and only one of them
  // typechecks once an optional property may not be explicitly undefined.
  const scope = profileId ? { profileId } : {};

  const recentEvents = await prisma.watchEvent.findMany({
    where: scope,
    orderBy: { watchedAt: "desc" },
    take: 50,
    distinct: ["imdbId"],
    select: { imdbId: true, type: true, seriesImdbId: true },
  });

  const movieIds = recentEvents.filter((e) => e.type === "movie").map((e) => e.imdbId);
  const seriesIds = recentEvents
    .filter((e) => e.type === "episode" && e.seriesImdbId)
    .map((e) => e.seriesImdbId!)
    .filter(Boolean);
  const allIds = [...new Set([...movieIds, ...seriesIds])];

  const allMetadata =
    allIds.length > 0
      ? await prisma.metadata.findMany({
          where: { imdbId: { in: allIds } },
          select: { imdbId: true, name: true, genres: true },
        })
      : [];

  const metaByImdbId = new Map(allMetadata.map((m) => [m.imdbId, m]));

  const ratings = await prisma.rating.findMany({
    where: scope,
    orderBy: { updatedAt: "desc" },
    take: 50,
    select: { imdbId: true, rating: true },
  });

  const genreFreq = new Map<string, number>();
  for (const id of allIds) {
    const meta = metaByImdbId.get(id);
    if (meta) {
      for (const g of meta.genres) {
        genreFreq.set(g, (genreFreq.get(g) ?? 0) + 1);
      }
    }
  }
  const topGenres = [...genreFreq.entries()]
    .sort((a, b) => b[1] - a[1])
    .slice(0, 5)
    .map(([g]) => g);

  const topRated = ratings
    .filter((r) => r.rating >= 8)
    .map((r) => {
      const meta = metaByImdbId.get(r.imdbId);
      return meta ? `${meta.name} (${r.rating}/10)` : null;
    })
    .filter((s): s is string => s !== null)
    .slice(0, 15);

  const recentTitles = recentEvents
    .slice(0, 20)
    .map((e) => {
      const id = e.type === "episode" && e.seriesImdbId ? e.seriesImdbId : e.imdbId;
      return metaByImdbId.get(id)?.name;
    })
    .filter((n): n is string => !!n);

  const watchedImdbIds = await getWatchedImdbIds(profileId);

  const avgRating =
    ratings.length > 0
      ? Math.round((ratings.reduce((sum, r) => sum + r.rating, 0) / ratings.length) * 10) / 10
      : null;

  return { topGenres, topRated, recentTitles, watchedImdbIds, avgRating };
};

/**
 * The most a provider's answer may hold once decoded. Far more than the longest
 * list of picks with its reasoning, and small enough to buffer for anyone.
 */
export const MAX_AI_RESPONSE_BYTES = 1024 * 1024;

/**
 * A model's answer without its reasoning (`<think>…</think>`) and the markdown
 * fence around it. An unclosed block stays, which is how a truncated answer is
 * told apart. Each step is one pass over the text: the provider is a server the
 * account chose, and a regex from every `<think>` to a missing `</think>` would
 * hold the event loop for everyone.
 */
export const cleanAiContent = (raw: string): string => {
  let kept = "";
  let from = 0;
  let blockStart = -1;
  for (const tag of raw.matchAll(/<\/?think>/gi)) {
    const closing = tag[0][1] === "/";
    if (!closing && blockStart === -1) blockStart = tag.index;
    else if (closing && blockStart !== -1) {
      kept += raw.slice(from, blockStart);
      from = tag.index + tag[0].length;
      blockStart = -1;
    }
  }
  const content = (kept + raw.slice(from)).trim().replace(/^```(?:json)?\s*/i, "").trimEnd();
  return (content.endsWith("```") ? content.slice(0, -3) : content).trim();
};

export const callAiProvider = async (
  config: AiProviderConfig,
  scope: OutboundScope,
  prompt: string,
  minTokens = 0,
  // Asked last, right before the request leaves: throwing sends nothing.
  confirmSend?: () => Promise<void>
): Promise<string> => {
  // Defense-in-depth: a config persisted before this validation existed (or by
  // a future code path that skips the route check) must still not be able to
  // drive an outbound request at a blocked SSRF target. Re-checked here rather
  // than trusted from save time because the hostname's DNS records can change
  // between the two.
  if (!(await resolveAiProviderUrl(config.url, undefined, scope))) {
    throw new Error("AI provider URL is not an allowed outbound target");
  }

  await confirmSend?.();

  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), 60_000);

  const configuredMaxTokens = Math.max(
    (config.payload.max_tokens as number | undefined) ?? 4096,
    MIN_AI_CONFIG_MAX_TOKENS
  );
  const payload = {
    ...config.payload,
    messages: [{ role: "user", content: prompt }],
    stream: false,
    // Never go below what the requested recommendation count needs, even if the
    // user's saved config specifies a smaller value — a low max_tokens silently
    // truncates the JSON array mid-response, which surfaces as a parse failure.
    max_tokens: Math.max(configuredMaxTokens, minTokens),
  };

  let data: { choices?: Array<{ message?: { content?: string } }> };
  // The 60 s bound covers the whole answer, body included: a provider that sends its headers and
  // then stalls would otherwise hold the request open until the HTTP client's own body timeout.
  try {
    // Pinned to the addresses the check above allows, so a name whose records
    // change after it (DNS rebinding) cannot move the connection inward; and
    // redirects are refused, so an allowed host cannot bounce the request —
    // Authorization header and all — to an address the check would reject.
    const response = await guardedFetch(config.url, scope, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...config.headers },
      body: JSON.stringify(payload),
      signal: controller.signal,
    });
    if (!response) {
      throw new Error("AI provider URL is not an allowed outbound target");
    }

    if (!response.ok) {
      // Deliberately do not echo the upstream response body: reflecting it would
      // turn this into an SSRF probe that leaks internal responses to the caller.
      throw new Error(`AI provider error (${response.status})`);
    }

    data = JSON.parse(await readBodyText(response, MAX_AI_RESPONSE_BYTES)) as typeof data;
  } finally {
    clearTimeout(timeoutId);
  }
  return cleanAiContent(data.choices?.[0]?.message?.content ?? "");
};

type AiRecItem = { title: string; year?: number; type: "movie" | "series"; reason: string };

const parseRecsFromContent = (content: string): AiRecItem[] => {
  // Try direct parse first (ideal case: AI returned only JSON)
  try {
    const parsed = JSON.parse(content);
    if (Array.isArray(parsed)) return parsed as AiRecItem[];
  } catch { /* not valid JSON on its own — fall through to bracket-matching */ }

  // Use bracket-matching to extract the first JSON array, avoiding greedy regex
  // overshoot when the AI appends trailing text containing "]"
  const start = content.indexOf("[");
  if (start === -1) {
    // An unterminated <think> block means generation was cut off by max_tokens
    // while still reasoning, before it ever got to the JSON — the fix is more
    // headroom, not better parsing.
    if (/<think>/i.test(content)) {
      throw new Error(
        "AI response was truncated mid-reasoning before producing any output — increase max_tokens"
      );
    }
    throw new Error("No JSON array in AI response");
  }

  let depth = 0;
  let end = -1;
  for (let i = start; i < content.length; i++) {
    if (content[i] === "[") depth++;
    else if (content[i] === "]") {
      depth--;
      if (depth === 0) {
        end = i;
        break;
      }
    }
  }

  if (end === -1) {
    throw new Error(
      "AI response was truncated before the JSON array closed — increase max_tokens or lower the recommendation limit"
    );
  }

  try {
    return JSON.parse(content.slice(start, end + 1)) as AiRecItem[];
  } catch (e) {
    throw new Error(
      `Failed to parse AI response as JSON: ${e instanceof Error ? e.message : String(e)}`,
      { cause: e }
    );
  }
};

// Guards against firing a duplicate background regeneration for the same cache
// key while one is already in flight (e.g. concurrent movie/series page-load
// requests both finding a just-filtered-short cached list).
const regeneratingCacheKeys = new Set<string>();

type AiRecommendations = { metas: StremioMetaPreview[]; reasons: Record<string, string> };

/** How many picks Discover and the Stremio catalogs ask for, and the most anything may. */
const LISTED_RECS = 20;
const MAX_RECS = 40;
/** Titles looked up for each one wanted: some are unknown to TMDB or already watched. */
const LOOKUPS_PER_REC = 2;

/** Without RPDB's posters, which carry its key: whoever answers a request adds them (lib/rpdb.ts). */
export const getAiRecommendations = async (
  type: "movie" | "series",
  limit: number,
  profileId: string,
  logger?: FastifyBaseLogger
): Promise<AiRecommendations | null> => {
  // Checked here as well as by the callers, and before the cache: picks made
  // before a profile became a kids profile aren't shown to it either.
  if (await isKidsProfile(profileId)) return null;

  // Made in two sizes and cut to what was asked: each size is a paid call to the
  // provider, so a caller can't start one for every number there is. Requests
  // that miss the cache together share the call.
  const size = limit <= LISTED_RECS ? LISTED_RECS : MAX_RECS;
  const made = await coalesce(`ai-recs:${type}:${size}:${profileId}`, () =>
    getRecommendationsOfSize(type, size, profileId, logger)
  );
  if (!made) return null;
  const metas = made.metas.slice(0, limit);
  return { metas, reasons: Object.fromEntries(metas.flatMap(({ id }) => (made.reasons[id] ? [[id, made.reasons[id]]] : []))) };
};

const getRecommendationsOfSize = async (
  type: "movie" | "series",
  limit: number,
  profileId: string,
  logger?: FastifyBaseLogger
): Promise<AiRecommendations | null> => {
  const cacheKey = `ai-recs:${type}:${limit}:${profileId}`;
  const cached = aiRecsCache.get(cacheKey);
  if (cached) {
    // The cache lives up to AI_RECS_TTL_MS and isn't purged on every watch event
    // (regeneration is rate-limited by shouldRefreshAiRecs), so titles watched
    // since the cache was populated must be filtered out here rather than relying
    // on the exclusion check at generation time.
    const watchedIds = await getWatchedImdbIds(profileId);
    const metas = cached.data.filter((m) => !watchedIds.has(m.id));
    const reasons = Object.fromEntries(
      Object.entries(cached.reasons ?? {}).filter(([id]) => !watchedIds.has(id))
    );

    // Filtering can leave fewer than `limit` items with nothing to top up from —
    // regenerate in the background (an LLM round trip is too slow to do inline)
    // so the next request gets a full list again.
    if (metas.length < limit && metas.length < cached.data.length && !regeneratingCacheKeys.has(cacheKey)) {
      regeneratingCacheKeys.add(cacheKey);
      aiRecsCache.delete(cacheKey);
      void getRecommendationsOfSize(type, limit, profileId, logger)
        .catch((error) => logger?.debug({ error }, "Background AI recs top-up failed"))
        .finally(() => regeneratingCacheKeys.delete(cacheKey));
    }

    return { metas, reasons };
  }

  // The provider the profile's own account set up: one account's taste
  // profile is never sent to another's provider, nor billed to its key.
  const owner = await accountOwnerForProfile(profileId);
  if (!owner) return null;
  const config = await getAiConfig(owner);
  if (!config) return null;

  try {
    const profile = await buildTasteProfile(profileId);
    const avgRatingStr = profile.avgRating !== null ? `${profile.avgRating}/10` : "unrated";
    const typeLabel = type === "movie" ? "movies" : "TV series";

    const prompt = `You are a ${type} recommendation engine with deep knowledge of film and television.

User taste profile:
- Top genres: ${profile.topGenres.join(", ") || "unknown"}
- Highly rated: ${profile.topRated.join(", ") || "none yet"}
- Recently watched: ${profile.recentTitles.join(", ") || "nothing yet"}
- Average rating they give: ${avgRatingStr}

Recommend exactly ${limit} ${typeLabel} this user has NOT already watched. Be specific and varied.

Return ONLY a JSON array, no other text, no markdown:
[
  {
    "title": "exact title",
    "year": release year as number,
    "type": "${type}",
    "reason": "one sentence why based on their taste"
  }
]`;

    // Without this floor a low configured max_tokens truncates the array well
    // before `limit` items are reached.
    const minTokens = BASE_TOKENS + limit * TOKENS_PER_RECOMMENDATION;
    const content = await callAiProvider(config, await outboundScopeForOwner(owner), prompt, minTokens, () =>
      refuseKidsProfile(profileId)
    );
    // The provider decides how many it answers with, and each is a TMDB search.
    const recs = parseRecsFromContent(content).slice(0, limit * LOOKUPS_PER_REC);

    const tmdb = await getTmdb();
    const metaType = type === "movie" ? MetadataType.movie : MetadataType.series;
    const metas: StremioMetaPreview[] = [];
    const reasons: Record<string, string> = {};

    for (const rec of recs) {
      if (metas.length >= limit) break;
      try {
        const results = await tmdb.search(metaType, rec.title);
        const [first] = results ?? [];
        if (!first) continue;
        if (profile.watchedImdbIds.has(first.imdbId)) continue;
        await upsertMetadata(first);
        metas.push({
          id: first.imdbId,
          type,
          name: first.name,
          poster: first.poster ?? undefined,
          year: first.year ?? undefined,
          description: first.description ?? undefined,
          genres: first.genres,
          rating: first.rating ?? undefined,
        });
        reasons[first.imdbId] = rec.reason;
      } catch (error) {
        logger?.debug({ error, title: rec.title }, "Skipped failed AI recommendation lookup");
      }
    }

    aiRecsCache.set(cacheKey, { data: metas, reasons }, { ttl: AI_RECS_TTL_MS });

    const now = new Date();
    const lastGeneratedKey = ownerKvKey(AI_LAST_RECS_GENERATED_AT_KEY, owner);
    await prisma.kV.upsert({
      where: { key: lastGeneratedKey },
      create: { key: lastGeneratedKey, value: now.toISOString(), updatedAt: now },
      update: { value: now.toISOString(), updatedAt: now },
    });

    return { metas, reasons };
  } catch (err) {
    // No TMDB key is a setup step not taken, not a fault (#642).
    if (isTmdbNotConfiguredError(err)) return null;
    if (err instanceof KidsProfileError) return null;
    logger?.error(err, "AI recommendations generation failed");
    return null;
  }
};

// The lists an account's last scheduled refresh couldn't make. The account's
// timestamp moves when either list is made, so it can't say this. In memory,
// like the picks themselves.
const unfinishedRefreshes = new Map<string, Array<"movie" | "series">>();

/**
 * The scheduled refresh: for each account with a provider, its first profile's
 * picks, once a week as Discover says ("refreshes in …"). The job runs more
 * often than that so an account due today isn't left until next week; until it
 * is due nothing is sent, except for a list that failed last time. Other profiles' picks lapse on their own after
 * `AI_RECS_TTL_MS` and are made again when that profile next opens Discover.
 */
export const refreshDueAiRecommendations = async (): Promise<void> => {
  for (const owner of await listAiOwners()) {
    const due = await shouldRefreshAiRecs(owner);
    const types = due ? (["movie", "series"] as const) : (unfinishedRefreshes.get(owner) ?? []);
    if (types.length === 0) continue;
    const profileId = await getDefaultProfileId(accountOfOwner(owner));
    if (await isKidsProfile(profileId)) continue;
    // Only now: a lookup above that fails must leave the list to be tried next time.
    unfinishedRefreshes.delete(owner);
    if (due) aiRecsCacheDeleteForProfiles([profileId]);
    const results = await Promise.allSettled(types.map((type) => getAiRecommendations(type, LISTED_RECS, profileId)));
    const failed = types.filter((_, i) => {
      const result = results[i];
      return result?.status !== "fulfilled" || result.value === null;
    });
    if (failed.length > 0) unfinishedRefreshes.set(owner, failed);
  }
};
