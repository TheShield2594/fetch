import { useCallback, useEffect, useRef, useState } from "react";
import { readCache } from "../utils/dataCache";
import type { CacheKey } from "../utils/cacheKeys";
import { useCachedState } from "./useCachedState";

/**
 * One independently-loading block of a page: its value, whether it is loading,
 * whether it failed, and the guard that keeps the newest answer.
 *
 * Discover had this written out five times — a `useRef` counter, two
 * `useState` flags, and three `token.current === token` checks per loader — and
 * the copies had drifted. One of them read the counter without advancing it,
 * which made it no guard at all in the direction that matters: a Retry never
 * invalidated the request it was retrying, so whichever finished last won, and
 * a stale failure could land on top of good recommendations.
 *
 * The value lives in `useCachedState`, so a section loaded once renders from
 * cache while it refetches — which is why `loading` starts false when there was
 * something cached to show.
 */

export type DiscoverSection<T> = {
  value: T;
  loading: boolean;
  failed: boolean;
  /** Fetch, then apply — unless a newer call has started in the meantime. */
  load: () => Promise<void>;
  /**
   * `load`, unless the cached value is recent enough to stand (#976). For the
   * mount effect: an explicit refresh — Retry, the title panel closing — calls
   * `load` and always asks.
   */
  loadIfStale: () => Promise<void>;
  /**
   * Marks whatever is in flight as superseded and returns the token of the run
   * that replaces it, for a caller that has to coordinate two sections at once.
   * Pass the token back to `isCurrent` to ask whether that run is still newest.
   */
  claim: () => number;
  isCurrent: (token: number) => boolean;
  setLoading: (loading: boolean) => void;
  setFailed: (failed: boolean) => void;
  /** Writes the value directly, for a caller that already has one. */
  set: (value: T) => void;
};

export function useDiscoverSection<TValue, TFetched = TValue>(
  /** The `useCachedState` key, and what a failure is logged under. */
  key: CacheKey<TValue>,
  initial: TValue,
  fetcher: () => Promise<TFetched>,
  options: {
    /**
     * How the fetched value becomes the section's value, for a section that
     * writes something beside it — the recommendation rails also carry a
     * per-title "why this" line. Runs only when this run is still the newest,
     * so the pair is written together or not at all.
     */
    apply?: ((fetched: TFetched, set: (value: TValue) => void) => void) | undefined;
    /**
     * Runs after the failure is recorded, for a section with something more to
     * say — the trending rail distinguishes "TMDB is not configured" from any
     * other error. Also only when this run is still the newest.
     *
     * In addition to `failed`, not instead of it: when it replaced the flag, a
     * failed trending load and an honestly empty one looked the same to the
     * page, which then called a quiet week "Unable to load trending content".
     */
    onError?: ((error: unknown) => void) | undefined;
  } = {}
): DiscoverSection<TValue> {
  const [cachedValue, set, meta] = useCachedState<TValue>(key, initial);
  const [loading, setLoading] = useState(!meta.hadCachedValue);
  const [failed, setFailed] = useState(false);
  const token = useRef(0);

  /*
   * A section whose key changes mid-mount — the trending rails, whose key
   * names the window they were asked about (#1299) — is a different question
   * with the same shape. `useCachedState` has re-read the new key, but the
   * value it returns still belongs to the key the section just left until
   * its queued swap lands on the next pass: one render of the old window's
   * answer arriving under the new one's name. That render is read, not only
   * painted — the lead picks its titles during it (#1083's freeze) — so serve
   * the new key's own cache for the rest of this one, and everything
   * downstream sees what the next pass will paint. The three state updates
   * below run during render for the same reason `useCachedState` performs
   * its own swap there: the flags must move with the render that observed
   * the change, or the rail would keep answering for the window it just left
   * while the new one's request was still in flight. `loading` starts as it
   * does on mount: false when the new key has a value to show.
   */
  const [previousKey, setPreviousKey] = useState(key);
  const keyChanged = previousKey !== key;
  if (keyChanged) {
    setPreviousKey(key);
    setFailed(false);
    setLoading(!meta.hadCachedValue);
  }
  const value = keyChanged ? readCache<TValue>(key) ?? initial : cachedValue;

  // A request still in flight for the key the section just left must not land
  // under the new one (a genre rail whose slot now holds another genre):
  // supersede it. Runs before the caller's own load effect, which claims anew.
  useEffect(() => {
    token.current += 1;
  }, [key]);

  const claim = useCallback(() => ++token.current, []);
  const isCurrent = useCallback((claimed: number) => token.current === claimed, []);

  /*
   * The fetcher and its two callbacks are read from a ref rather than closed
   * over, so that `load` is stable for the life of the section.
   *
   * That is not a nicety: the effect that runs these on mount and on a profile
   * switch is keyed on `load`, so a `load` that changed identity every render
   * would re-run the effect every render — which is an infinite loop, and
   * exactly what an inline `apply` arrow at a call site produces. Holding them
   * here means a caller cannot cause it by writing the obvious thing.
   */
  const latest = useRef({ fetcher, ...options });
  useEffect(() => {
    latest.current = { fetcher, ...options };
  });

  const load = useCallback(async () => {
    const claimed = ++token.current;
    setLoading(true);
    setFailed(false);
    try {
      const fetched = await latest.current.fetcher();
      if (token.current !== claimed) return;
      const apply = latest.current.apply;
      if (apply) apply(fetched, set);
      else set(fetched as unknown as TValue);
    } catch (error) {
      console.error(`Failed to load ${key}:`, error);
      if (token.current !== claimed) return;
      setFailed(true);
      latest.current.onError?.(error);
    } finally {
      if (token.current === claimed) setLoading(false);
    }
    // `set` is useCachedState's setter, memoised on the key.
  }, [key, set]);

  const { isFresh } = meta;
  const loadIfStale = useCallback(async () => {
    if (isFresh()) {
      setLoading(false);
      setFailed(false);
      return;
    }
    await load();
  }, [isFresh, load]);

  return { value, loading, failed, load, loadIfStale, claim, isCurrent, setLoading, setFailed, set };
}
