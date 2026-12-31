import { LRUCache } from "lru-cache";
import type { CollectionRef, Credits, EpisodeInfo, MetadataPayload, PersonDetail, SeasonInfo, ShowDetails, TitleCollection, TitleVideo, TmdbCertification, TmdbRegionProvider, WatchProviders } from "../tmdb.js";
import type { StremioMetaPreview } from "./types.js";

export type TrendingCacheEntry = { data: StremioMetaPreview[]; reasons?: Record<string, string> };

export const TRENDING_CACHE_TTL_MS = 30 * 60 * 1000;
export const CAST_CACHE_TTL_MS = 60 * 60 * 1000;
export const WATCH_PROVIDERS_CACHE_TTL_MS = 24 * 60 * 60 * 1000;
export const EXTERNAL_IDS_CACHE_TTL_MS = 7 * 24 * 60 * 60 * 1000;
// A title TMDB knows no IMDb id for is one Fetch drops from every catalog
// and every search, so this is the entry that decides whether something is
// findable at all — and it is the one most likely to change, because the usual
// fix is somebody filling the field in on TMDB. A week of remembering "no" made
// that correction take a week to arrive.
export const EXTERNAL_IDS_MISS_CACHE_TTL_MS = 6 * 60 * 60 * 1000;
// next_episode_to_air/status rarely change within a day; this is refetched on every
// /calendar load and dashboard "Upcoming" widget render for every in-progress series.
export const SHOW_DETAILS_CACHE_TTL_MS = 3 * 60 * 60 * 1000;
// Short-lived: this only exists to collapse the burst of watched-history lookups
// that back-to-back requests (e.g. the movie + series AI recs calls on page load)
// trigger, not to serve as a source of truth — kept well under a minute so a
// just-recorded watch event is reflected almost immediately.
export const WATCHED_IMDB_IDS_CACHE_TTL_MS = 30 * 1000;

export const trendingCache = new LRUCache<string, TrendingCacheEntry>({ max: 100, ttl: TRENDING_CACHE_TTL_MS });
// Apart from the rest: its keys hold a region the caller names, and working
// through them all would push every other catalog out.
export const streamingCache = new LRUCache<string, TrendingCacheEntry>({ max: 100, ttl: TRENDING_CACHE_TTL_MS });
export const watchedImdbIdsCache = new LRUCache<string, Set<string>>({
  max: 200,
  ttl: WATCHED_IMDB_IDS_CACHE_TTL_MS,
});
export const castCache = new LRUCache<string, Credits>({ max: 500, ttl: CAST_CACHE_TTL_MS });
// Every show in progress is looked up for one Continue Watching list, so it
// has to hold a large library: at 500 one evicted its own first entries.
export const seasonsCache = new LRUCache<string, SeasonInfo[]>({ max: 5000, ttl: CAST_CACHE_TTL_MS });
/** A series' specials episode count (#1308); 0 for none. Filled beside `seasonsCache`. */
export const specialsCache = new LRUCache<string, number>({ max: 500, ttl: CAST_CACHE_TTL_MS });
export const episodesCache = new LRUCache<string, EpisodeInfo[]>({ max: 1000, ttl: CAST_CACHE_TTL_MS });
// Trailers are added around a release, not by the minute.
export const videosCache = new LRUCache<string, TitleVideo[]>({ max: 1000, ttl: CAST_CACHE_TTL_MS });
// Logo art changes about as often as a cast list does.
export const logoCache = new LRUCache<string, { logo: string | null }>({ max: 1000, ttl: CAST_CACHE_TTL_MS });
// A film's franchise (#1015). The ref is only asked of TMDB for a row that
// predates the stored column, or a film in none; the parts change when a new
// film is announced, which a day covers.
export const collectionRefCache = new LRUCache<string, { ref: CollectionRef | null }>({ max: 1000, ttl: WATCH_PROVIDERS_CACHE_TTL_MS });
export const collectionCache = new LRUCache<string, { collection: TitleCollection | null }>({ max: 500, ttl: WATCH_PROVIDERS_CACHE_TTL_MS });
// A person and their filmography (#1300): a fan-out of IMDb-id lookups when
// cold, and a filmography changes about as often as a franchise does.
export const personCache = new LRUCache<string, { person: PersonDetail }>({ max: 200, ttl: WATCH_PROVIDERS_CACHE_TTL_MS });
export const watchProvidersCache = new LRUCache<string, WatchProviders>({
  max: 1000,
  ttl: WATCH_PROVIDERS_CACHE_TTL_MS,
});
// The services TMDB lists for one region and media type (#1283), for the Home
// folders builder. TMDB adds a service now and then; a day covers it.
export const regionWatchProvidersCache = new LRUCache<string, TmdbRegionProvider[]>({
  max: 200,
  ttl: WATCH_PROVIDERS_CACHE_TTL_MS,
});
// A country's film age ratings (#1310) for Search's "Age rating" filter. They
// change about once a decade; a day keeps TMDB to one request per region.
export const certificationsCache = new LRUCache<string, TmdbCertification[]>({
  max: 100,
  ttl: WATCH_PROVIDERS_CACHE_TTL_MS,
});
export const externalIdsCache = new LRUCache<string, { imdbId: string | null }>({
  max: 5000,
  ttl: EXTERNAL_IDS_CACHE_TTL_MS,
});
// Sized for a whole library rather than a page of one: the hourly episode
// notification job walks every still-airing show every profile tracks, so at
// 1000 a large library evicted its own earliest entries before the sweep ended
// and refetched all of them on the next tick — the cache never warmed, which is
// the one case it was there for. Entries are keyed by language and TMDB id, so
// profiles tracking the same show share one.
export const showDetailsCache = new LRUCache<string, { details: ShowDetails }>({
  max: 5000,
  ttl: SHOW_DETAILS_CACHE_TTL_MS,
});

// A search costs a list request per page plus an external-id lookup per result,
// and it runs while someone is typing. Ten minutes is long enough to cover a
// query being refined and returned to, and short enough that a title added to
// TMDB today is findable today.
export const SEARCH_CACHE_TTL_MS = 10 * 60 * 1000;

// An empty result is held only long enough to absorb the burst of a query being
// typed. Holding "nothing matched" for ten minutes would make the one answer
// worth re-asking for the one that sticks — including right after the TMDB key
// or the language setting that caused it has been fixed.
export const SEARCH_MISS_CACHE_TTL_MS = 30 * 1000;

// A search answer, with how deep into TMDB's pages it read (#1123): the
// ranked search pages internally, so the next page to offer is the one after
// the last one read, not page two, which it has already been through.
export type SearchOutcome = {
  results: MetadataPayload[];
  lastPage: number;
  totalPages: number;
  /**
   * The people whose known-for titles the results came from (#1302), when the
   * query matched no title and the search fell back to `/search/person`. Empty
   * when the titles matched directly.
   */
  people: SearchPerson[];
};

/** A person a search borrowed titles from (#1302), for "Showing titles for ...". */
export type SearchPerson = { id: number; name: string; photo: string | null };

export const searchCache = new LRUCache<string, SearchOutcome>({
  max: 300,
  ttl: SEARCH_CACHE_TTL_MS,
});

// Identical searches in flight together share one, rather than each starting
// its own fan-out: a debounced search box that has already aborted its previous
// request in the browser has not stopped the work it started here.
export const searchLookups = new Map<string, Promise<SearchOutcome>>();

// Every profile-scoped request resolves its profile before doing anything else, so
// one dashboard load — around a dozen requests fired in parallel — pays a dozen
// identical profile lookups before any real work starts. This collapses them.
//
// Short-lived on purpose, and cleared outright whenever a profile is created,
// updated or deleted, so a PIN change or a removed profile takes effect on the
// next request rather than after the TTL. Only positive lookups are cached;
// resolving an unknown profile ID is a 404 path, not a hot one.
export const PROFILE_CACHE_TTL_MS = 30 * 1000;

export type CachedProfile = {
  id: string;
  pinHash: string | null;
  accountId: string | null;
  stremioKeyGeneration: number;
};

export const profileCache = new LRUCache<string, CachedProfile[]>({
  max: 100,
  ttl: PROFILE_CACHE_TTL_MS,
});

// The dashboard fires its requests in parallel, so they all reach the cache
// before the first lookup has resolved and a plain read-through cache would let
// every one of them issue the same query. In-flight lookups are shared here so
// the burst really does collapse to one round trip, rather than only the
// requests that arrive after it completes.
export const profileLookups = new Map<string, Promise<CachedProfile[]>>();

export const profileCacheClear = () => {
  profileCache.clear();
  profileLookups.clear();
};

// A metadata backfill that comes back empty — TMDB has no match for that IMDb ID
// under the type the item is filed as, which happens when the two disagree on
// whether something is a movie or a series — would otherwise be retried on every
// single list load. Park those IDs instead of hammering TMDB for a row that is
// not going to appear.
export const METADATA_BACKFILL_COOLDOWN_MS = 6 * 60 * 60 * 1000;

export const metadataBackfillCooldownCache = new LRUCache<string, true>({
  max: 5000,
  ttl: METADATA_BACKFILL_COOLDOWN_MS,
});

export const trendingCacheGet = (key: string): TrendingCacheEntry | undefined => trendingCache.get(key);

export const trendingCacheSet = (key: string, entry: TrendingCacheEntry, ttl?: number) => {
  trendingCache.set(key, entry, ttl !== undefined ? { ttl } : undefined);
};

// A profile's AI recommendations (`ai-recs:<type>:<limit>:<profileId>`). Their
// own instance rather than a corner of `trendingCache`: that one is shared by
// every account's catalog requests, so a burst of those could evict the LLM
// round trips these stand for, and the other way round.
export const aiRecsCache = new LRUCache<string, TrendingCacheEntry>({ max: 200, ttl: TRENDING_CACHE_TTL_MS });

const AI_RECS_PREFIX = "ai-recs:";

// The Stremio addon's AI catalog (`ai-recs:<type>:<profileId>`) still sits in
// `trendingCache`, so both are swept; either way the profile id is the last
// segment of the key.
const deleteAiRecsWhere = (matches: (profileId: string) => boolean) => {
  for (const cache of [aiRecsCache, trendingCache]) {
    for (const key of [...cache.keys()]) {
      if (key.startsWith(AI_RECS_PREFIX) && matches(key.slice(key.lastIndexOf(":") + 1))) cache.delete(key);
    }
  }
};

/**
 * Drops the cached AI recommendations of these profiles, and nobody else's: a
 * request may only throw away what its own account's profiles would regenerate.
 */
export const aiRecsCacheDeleteForProfiles = (profileIds: Iterable<string>) => {
  const ids = new Set(profileIds);
  if (ids.size > 0) deleteAiRecsWhere((profileId) => ids.has(profileId));
};

/** Every profile's — for the install-wide jobs, never for one account's request. */
export const aiRecsCacheClear = () => deleteAiRecsWhere(() => true);

// Settings and credentials live in the same KV table and are read on paths that
// run per request: `getTmdb()` resolves the language and the API key on every
// call, and it is called inside every `loadCached` fetcher, so one detail-panel
// load pays a handful of identical KV round trips before any TMDB request goes
// out. Profiles already get this treatment (above) for the same reason; these
// change far less often and had nothing.
//
// Short-lived, and invalidated per key on write (`lib/kv.ts`), so a saved
// setting takes effect on the next request rather than after the TTL — the TTL
// is only the backstop for a write that happened in another process.
export const KV_CACHE_TTL_MS = 30 * 1000;

// Wrapped rather than bare because a missing row is a cacheable answer: a fresh
// install has no language or region row at all, and `undefined` already means
// "not cached".
export const kvCache = new LRUCache<string, { value: string | null }>({
  max: 100,
  ttl: KV_CACHE_TTL_MS,
});

// Same argument as `profileLookups`: the dashboard's parallel requests all
// reach a cold key before the first read resolves, so the burst only collapses
// if in-flight reads are shared too.
export const kvLookups = new Map<string, Promise<string | null>>();

export const kvCacheClear = () => {
  kvCache.clear();
  kvLookups.clear();
};

// A title whose row can never satisfy the detail panel's completeness check —
// no OMDb key saved, a show TMDB lists no episode runtime for, a film OMDb has
// no scores for — is refetched once and then served from the row for this long,
// rather than paying for TMDB and OMDb again on every single open.
export const DETAIL_REFETCH_COOLDOWN_MS = 6 * 60 * 60 * 1000;

export const detailRefetchCooldownCache = new LRUCache<string, true>({
  max: 5000,
  ttl: DETAIL_REFETCH_COOLDOWN_MS,
});
