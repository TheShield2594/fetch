import { act, renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { TrendingMeta } from "../api";
import { ToastProvider } from "./useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { useLibraryMarks } from "./useLibraryMarks";
import { cacheKeys } from "../utils/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getWatchedTitles: vi.fn(),
      getLists: vi.fn(),
      getAllListItems: vi.fn(),
    },
  };
});

const { api } = await import("../api");

const ALIEN = { id: "tt-alien", type: "movie", name: "Alien" } as TrendingMeta;
const WATCHLIST = { id: "l-watch", name: "Watchlist", kind: "watchlist" as const, itemCount: 0 };

function wrapper({ children }: { children: ReactNode }) {
  return (
    <MemoryRouter>
      <ToastProvider>{children}</ToastProvider>
    </MemoryRouter>
  );
}

/** A promise and the function that settles it, for a read that lands late. */
function deferred<T>() {
  let resolve: (value: T) => void = () => {};
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

describe("useLibraryMarks", () => {
  beforeEach(() => {
    resetDataCacheForTests();
    vi.mocked(api.getLists).mockResolvedValue({ lists: [WATCHLIST] });
    vi.mocked(api.getAllListItems).mockResolvedValue({ items: [] });
  });

  // #1398 review: a read asked for before a tick can't take the tick back.
  it("keeps a title marked watched here when an older read lands after it", async () => {
    const late = deferred<{ movies: string[]; series: string[] }>();
    vi.mocked(api.getWatchedTitles).mockReturnValue(late.promise as never);
    const { result } = renderHook(() => useLibraryMarks(vi.fn()), { wrapper });
    const actionsOrNull = () => result.current.cardState(ALIEN).actions ?? null;
    const actions = () => actionsOrNull()!;

    act(() => actions().onWatched?.());
    expect(result.current.cardState(ALIEN).watched).toBe(true);

    await act(async () => late.resolve({ movies: [], series: [] }));
    expect(result.current.cardState(ALIEN).watched).toBe(true);
  });

  it("keeps a watchlist add made here when an older read of the lists lands after it", async () => {
    vi.mocked(api.getWatchedTitles).mockResolvedValue({ movies: [], series: [] });
    // The lists are already known (Discover filled the cache); the mount's
    // read of them is slow, and answers from before the add.
    const { writeCache } = await import("../utils/dataCache");
    writeCache(cacheKeys.listsDiscoverMembership, { lists: [WATCHLIST], members: {} });
    const late = deferred<{ items: [] }>();
    vi.mocked(api.getAllListItems).mockReturnValueOnce(late.promise as never);
    const { result } = renderHook(() => useLibraryMarks(vi.fn()), { wrapper });
    const actionsOrNull = () => result.current.cardState(ALIEN).actions ?? null;
    const actions = () => actionsOrNull()!;
    await waitFor(() => expect(actions().watchlist).not.toBeNull());

    act(() => actions().watchlist!.onChange(true));
    expect(actions().watchlist!.member).toBe(true);

    await act(async () => late.resolve({ items: [] }));
    expect(actions().watchlist!.member).toBe(true);
  });
});
