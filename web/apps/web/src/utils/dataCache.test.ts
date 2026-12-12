import { afterEach, describe, expect, it, vi } from "vitest";
import {
  allFresh,
  getCacheScope,
  invalidate,
  isFresh,
  readCache,
  resetDataCacheForTests,
  setCacheScope,
  subscribe,
  subscribeScope,
  writeCache,
  writeCacheForScope,
} from "./dataCache";
import { testCacheKey } from "../test/cacheKeys";

afterEach(() => resetDataCacheForTests());

describe("dataCache", () => {
  it("reads back synchronously — the whole point, since render can't await", () => {
    writeCache(testCacheKey("watchlist"), [1, 2, 3]);
    expect(readCache(testCacheKey<number[]>("watchlist"))).toEqual([1, 2, 3]);
  });

  it("hides an entry once it is past the caller's max age", () => {
    writeCache(testCacheKey("stats"), { plays: 4 });
    expect(readCache(testCacheKey("stats"), 10_000)).toEqual({ plays: 4 });
    expect(readCache(testCacheKey("stats"), -1)).toBeUndefined();
  });

  it("separates freshness from usability", () => {
    writeCache(testCacheKey("history"), []);
    // Usable and recent: no refetch needed.
    expect(isFresh(testCacheKey("history"), 10_000)).toBe(true);
    // Usable but past its freshness window: show it, revalidate behind it.
    expect(isFresh(testCacheKey("history"), -1)).toBe(false);
    expect(readCache(testCacheKey("history"), 10_000)).toEqual([]);
  });

  it("calls a set of keys fresh only when every one of them is", () => {
    writeCache(testCacheKey("a"), 1);
    writeCache(testCacheKey("b"), 2);
    expect(allFresh([testCacheKey("a"), testCacheKey("b")])).toBe(true);
    // One missing — never fetched, or dropped by a write — and the set isn't.
    expect(allFresh([testCacheKey("a"), testCacheKey("b"), testCacheKey("c")])).toBe(false);
    invalidate(testCacheKey("b"));
    expect(allFresh([testCacheKey("a"), testCacheKey("b")])).toBe(false);
    // Nothing to vouch for is not fresh.
    expect(allFresh([])).toBe(false);
  });

  it("notifies subscribers so two widgets on one key can't drift apart", () => {
    const listener = vi.fn();
    subscribe(testCacheKey("lists"), listener);
    writeCache(testCacheKey("lists"), ["a"]);
    expect(listener).toHaveBeenCalledTimes(1);
    invalidate(testCacheKey("lists"));
    expect(listener).toHaveBeenCalledTimes(2);
    expect(readCache(testCacheKey("lists"))).toBeUndefined();
  });

  it("invalidates by prefix, so one write can clear a family of keys", () => {
    writeCache(testCacheKey("lists:a"), 1);
    writeCache(testCacheKey("lists:b"), 2);
    writeCache(testCacheKey("history"), 3);
    invalidate(testCacheKey("lists"));
    expect(readCache(testCacheKey("lists:a"))).toBeUndefined();
    expect(readCache(testCacheKey("lists:b"))).toBeUndefined();
    expect(readCache(testCacheKey("history"))).toBe(3);
  });

  describe("scoping", () => {
    it("keeps one profile from reading another's entries", () => {
      setCacheScope("profile-a#0");
      writeCache(testCacheKey("watchlist"), ["a's row"]);

      setCacheScope("profile-b#0");
      expect(readCache(testCacheKey("watchlist"))).toBeUndefined();
    });

    it("drops a write whose scope is no longer active", () => {
      // A route prefetch captures the scope before it awaits. If the profile
      // changes while that request is in flight, the answer belongs to whoever
      // asked for it — storing it now would show one profile another's data.
      setCacheScope("profile-a#0");
      const captured = getCacheScope();

      setCacheScope("profile-b#0");
      writeCacheForScope(captured, testCacheKey("lists:all"), ["a's lists"]);

      expect(readCache(testCacheKey("lists:all"))).toBeUndefined();
    });

    it("still writes when the scope held throughout", () => {
      setCacheScope("profile-a#0");
      writeCacheForScope(getCacheScope(), testCacheKey("lists:all"), ["a's lists"]);
      expect(readCache(testCacheKey("lists:all"))).toEqual(["a's lists"]);
    });

    it("tells subscribers the identity moved, not just that a key did", () => {
      const onScope = vi.fn();
      const unsubscribe = subscribeScope(onScope);

      setCacheScope("profile-a#0");
      expect(onScope).toHaveBeenCalledTimes(1);

      // Setting the same scope again isn't a change, so it isn't an event.
      setCacheScope("profile-a#0");
      expect(onScope).toHaveBeenCalledTimes(1);

      unsubscribe();
      setCacheScope("profile-b#0");
      expect(onScope).toHaveBeenCalledTimes(1);
    });

    it("keeps a subscription reachable across a scope change", () => {
      // Registering under the scoped key stranded every listener that outlived a
      // profile switch: nothing writes to the old scope again, so the refresh
      // after a mutation never arrived and the view sat stale forever.
      const listener = vi.fn();
      setCacheScope("profile-a#0");
      subscribe(testCacheKey("lists:all"), listener);

      setCacheScope("profile-b#0");
      writeCache(testCacheKey("lists:all"), ["b's lists"]);

      expect(listener).toHaveBeenCalledTimes(1);
    });
  });
});
