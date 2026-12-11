import { afterEach, describe, expect, it } from "vitest";
import { act, renderHook } from "@testing-library/react";
import { invalidate, writeCache } from "../utils/dataCache";
import { useDiscoverSection } from "./useDiscoverSection";
import { testCacheKey } from "../test/cacheKeys";

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => (resolve = r));
  return { promise, resolve };
}

afterEach(() => invalidate(testCacheKey("test:section")));

describe("useDiscoverSection", () => {
  it("drops an answer still in flight for the key it left", async () => {
    // A genre slot that held Sci-Fi now holds Comedy, whose answer is already
    // cached: Sci-Fi's late answer must not land under Comedy's name.
    const scifi = deferred<string>();
    writeCache(testCacheKey<string>("test:section:comedy"), "comedy");
    const { result, rerender } = renderHook(
      ({ name, fetcher }: { name: string; fetcher: () => Promise<string> }) =>
        useDiscoverSection(testCacheKey<string>(`test:section:${name}`), "", fetcher),
      { initialProps: { name: "scifi", fetcher: () => scifi.promise } }
    );

    let pending!: Promise<void>;
    act(() => {
      pending = result.current.load();
    });
    rerender({ name: "comedy", fetcher: async () => "comedy (fetched)" });
    // Fresh in the cache, so nothing is asked and no newer run claims the slot.
    await act(async () => {
      await result.current.loadIfStale();
    });
    expect(result.current.value).toBe("comedy");

    await act(async () => {
      scifi.resolve("scifi");
      await pending;
    });
    expect(result.current.value).toBe("comedy");
  });
});
