import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError, type CatalogList } from "../api";
import { invalidate, readCache, resetDataCacheForTests, writeCache } from "../utils/dataCache";
import { type ListTitle, useListMembership } from "./useListMembership";
import { cacheKeys, cachePrefixes } from "../utils/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: { addToList: vi.fn(), removeFromList: vi.fn(), createList: vi.fn() },
  };
});

const { api } = await import("../api");
const addToList = vi.mocked(api.addToList);
const removeFromList = vi.mocked(api.removeFromList);
const createList = vi.mocked(api.createList);

const WATCH: CatalogList = { id: "l-watch", name: "Watchlist", kind: "watchlist", itemCount: 4 };
const SCIFI: CatalogList = { id: "l-scifi", name: "Sci-Fi Night", kind: "custom", itemCount: 2 };
const TITLE: ListTitle = { type: "movie", imdbId: "tt-solaris", name: "Solaris" };

const notify = vi.fn();
const apply = vi.fn();

// What the api layer does as a list write lands: the "lists:" prefix — with
// "lists:all" under it — is dropped rather than served stale. A patch that
// only works without this only works in a test.
const asTheApiLayerWould = (mock: ReturnType<typeof vi.fn>) =>
  mock.mockImplementation(async () => {
    invalidate(cachePrefixes.lists);
    return undefined as never;
  });

// The harness plays a caller that has nothing of its own to say about
// membership — `apply` is a no-op — so what the tests see is what the hook
// does to the shared cache, which is the rail's only source of a row's count.
function Harness({ list = WATCH }: { list?: CatalogList }) {
  const membership = useListMembership(notify);
  return (
    <>
      <button type="button" onClick={() => void membership.setMembership(list, TITLE, true, apply)}>add</button>
      <button type="button" onClick={() => void membership.setMembership(list, TITLE, false, apply)}>remove</button>
      <button
        type="button"
        onClick={() => void membership.createListWithTitle("Tarkovsky", TITLE, { onCreated: vi.fn(), apply: vi.fn() })}
      >
        create
      </button>
    </>
  );
}

const cachedLists = () => readCache<CatalogList[]>(cacheKeys.listsAll);
const countOf = (listId: string) => cachedLists()?.find((list) => list.id === listId)?.itemCount;

beforeEach(() => {
  vi.clearAllMocks();
  resetDataCacheForTests();
  writeCache(cacheKeys.listsAll, [WATCH, SCIFI]);
});

describe("useListMembership", () => {
  it("raises the rail's count for the list on a confirmed add", async () => {
    const user = userEvent.setup();
    asTheApiLayerWould(addToList);
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "add" }));

    await waitFor(() => expect(countOf("l-watch")).toBe(5));
    expect(countOf("l-scifi")).toBe(2);
  });

  it("lowers the count on a confirmed removal, and raises it again on the Undo", async () => {
    const user = userEvent.setup();
    asTheApiLayerWould(removeFromList);
    asTheApiLayerWould(addToList);
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "remove" }));

    await waitFor(() => expect(countOf("l-watch")).toBe(3));

    const removal = notify.mock.calls.find(([, tone]) => tone === "info");
    expect(removal?.[2]).toMatchObject({ action: { label: "Undo" } });
    await act(async () => void removal?.[2].action.onAction());

    await waitFor(() => expect(countOf("l-watch")).toBe(4));
  });

  // #1016: the rail's "Shared with you" rows keep their own copy of the count.
  // The rail asks for its shared rows again whenever they are dropped, so
  // their count comes from the server; a patch from a copy taken before the
  // request could put back an older count over that answer.
  it("leaves a shared list's rows to the rail's refetch, never writing back an older copy", async () => {
    const user = userEvent.setup();
    const SHARED: CatalogList = {
      id: "l-shared",
      name: "Movie night",
      kind: "custom",
      itemCount: 7,
      role: "edit",
      owner: { profileId: "p-sam", name: "Sam" },
    };
    writeCache(cacheKeys.listsShared, [SHARED]);
    // The rail's refetch answers, with another add counted, before this one confirms.
    addToList.mockImplementation(async () => {
      invalidate(cachePrefixes.lists);
      writeCache(cacheKeys.listsShared, [{ ...SHARED, itemCount: 9 }]);
      return undefined as never;
    });
    render(<Harness list={SHARED} />);

    await user.click(screen.getByRole("button", { name: "add" }));
    await waitFor(() => expect(notify).toHaveBeenCalled());
    expect(readCache<CatalogList[]>(cacheKeys.listsShared)?.[0]?.itemCount).toBe(9);
    // Not one of the profile's own lists, so no row of it is filed under those.
    expect(cachedLists()?.some((list) => list.id === SHARED.id) ?? false).toBe(false);
  });

  it("leaves the count alone when the title was already there", async () => {
    const user = userEvent.setup();
    addToList.mockRejectedValue(new ApiError("Item already exists in this list", 409));
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "add" }));

    await waitFor(() => expect(notify).toHaveBeenCalledWith('Added "Solaris" to Watchlist', "success"));
    expect(countOf("l-watch")).toBe(4);
  });

  it("leaves the count alone when the add fails", async () => {
    const user = userEvent.setup();
    addToList.mockRejectedValue(new Error("list is full"));
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "add" }));

    await waitFor(() => expect(notify).toHaveBeenCalledWith("Couldn't add \"Solaris\" (list is full)", "error"));
    expect(countOf("l-watch")).toBe(4);
  });

  it("never drops a count below zero", async () => {
    const user = userEvent.setup();
    writeCache(cacheKeys.listsAll, [{ ...SCIFI, itemCount: 0 }]);
    asTheApiLayerWould(removeFromList);
    render(<Harness list={SCIFI} />);

    await user.click(screen.getByRole("button", { name: "remove" }));

    await waitFor(() => expect(notify).toHaveBeenCalledWith('Removed "Solaris" from Sci-Fi Night', "info", expect.anything()));
    expect(countOf("l-scifi")).toBe(0);
  });

  it("files a list made with its title, counted at one", async () => {
    const user = userEvent.setup();
    createList.mockImplementation(async () => {
      invalidate(cachePrefixes.lists); // both of the flow's writes drop the key
      return { list: { id: "l-new", name: "Tarkovsky", kind: "custom", itemCount: 0 } };
    });
    asTheApiLayerWould(addToList);
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "create" }));

    await waitFor(() => {
      expect(cachedLists()).toHaveLength(3);
      expect(cachedLists()?.find((list) => list.id === "l-new")).toMatchObject({ name: "Tarkovsky", itemCount: 1 });
    });
  });

  it("files a made list at zero when the add into it failed", async () => {
    const user = userEvent.setup();
    createList.mockImplementation(async () => {
      invalidate(cachePrefixes.lists);
      return { list: { id: "l-new", name: "Tarkovsky", kind: "custom", itemCount: 0 } };
    });
    addToList.mockRejectedValue(new Error("list is full"));
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "create" }));

    await waitFor(() => expect(cachedLists()?.find((list) => list.id === "l-new")).toMatchObject({ itemCount: 0 }));
    expect(countOf("l-watch")).toBe(4);
    expect(countOf("l-scifi")).toBe(2);
  });

  it("doesn't file a made list the cache already has", async () => {
    const user = userEvent.setup();
    // No api-layer drop simulated here: the point is the guard, and a skip
    // leaves whatever the cache held untouched rather than re-filing it.
    createList.mockResolvedValue({ list: WATCH });
    addToList.mockResolvedValue(undefined as never);
    render(<Harness />);

    await user.click(screen.getByRole("button", { name: "create" }));

    await waitFor(() => expect(notify).toHaveBeenCalledWith('Created "Watchlist" and added "Solaris"', "success"));
    expect(cachedLists()).toHaveLength(2);
    expect(countOf("l-watch")).toBe(4);
  });
});
