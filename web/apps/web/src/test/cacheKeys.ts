import type { CacheKey } from "../utils/cacheKeys";

/**
 * A data-cache key for a test of the cache itself, whose keys are made up and
 * hold whatever the test puts there. The app builds its keys in
 * `utils/cacheKeys` only; this is the tests' way around that, and nothing
 * outside a test may import it.
 */
export const testCacheKey = <T = unknown>(raw: string): CacheKey<T> => raw as CacheKey<T>;

/**
 * A real key, loosened so a test can store a partial fixture under it (`{ id }`
 * for a whole list) without spelling out every field the page never reads.
 */
export const looseCacheKey = (key: string): CacheKey<unknown> => key as CacheKey<unknown>;
