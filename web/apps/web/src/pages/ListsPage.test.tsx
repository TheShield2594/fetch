import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from "react-router";
import type { CatalogList, ListItemWithMeta } from "../api";
import { ApiError, OfflineWriteQueuedError } from "../api/client";
import { ToastProvider } from "../hooks/useToast";
import { ListsPage } from "./ListsPage";
import { listMembersApi } from "../api/listMembers";
import { writeCache } from "../utils/dataCache";
import { sortItems } from "../utils/listArrangement";
import { listOrderFingerprint } from "@fetch/shared/list-order";
import { ProfileProvider } from "../hooks/useProfile";
import { cacheKeys } from "../utils/cacheKeys";
import { looseCacheKey } from "../test/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getLists: vi.fn(),
      getListItems: vi.fn(),
      createList: vi.fn(),
      deleteList: vi.fn(),
      getListUses: vi.fn(),
      updateList: vi.fn(),
      reorderList: vi.fn(),
      reorderLists: vi.fn(),
      getListArt: vi.fn(),
      removeFromListBulk: vi.fn(),
      addToListBulk: vi.fn(),
      addToList: vi.fn(),
      removeFromList: vi.fn(),
      search: vi.fn(),
      getCollections: vi.fn(),
      saveCollections: vi.fn(),
      getAddonConfig: vi.fn(),
      updateAddonConfig: vi.fn(),
      getWatchedTitles: vi.fn(),
      logWatch: vi.fn(),
      previewCollectionSource: vi.fn(),
      searchTmdbEntities: vi.fn(),
      getRegionWatchProviders: vi.fn(),
    },
  };
});

// #1016: sharing with the account's other profiles, and leaving a shared list.
vi.mock("../api/listMembers", () => ({
  listMembersApi: {
    getSharedLists: vi.fn(),
    leaveList: vi.fn(),
    getListMembers: vi.fn(),
    setListMember: vi.fn(),
    removeListMember: vi.fn(),
  },
}));

// The panel fetches metadata and history of its own the moment an item opens;
// none of that is what this file is about.
vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
  useDetailPanel: () => ({
    selectedItem: null,
    setSelectedItem: vi.fn(),
    panelHistory: [],
    setPanelHistory: vi.fn(),
    panelHistoryLoading: false,
  }),
}));

// The real panel plumbing, with every mounted close handler in hand (the index
// and an open list each have one), so a case can close a panel that wrote.
type CloseHandler = { current: (event: { wrote: boolean; titles: unknown[] }) => void };
const titleClose = vi.hoisted(() => ({ handlers: new Set<CloseHandler>() }));
vi.mock("../components/media-detail/titlePanel", async (importOriginal) => {
  const { useEffect, useRef } = await import("react");
  return {
    ...(await importOriginal<typeof import("../components/media-detail/titlePanel")>()),
    useOnTitleClose: (handler: CloseHandler["current"]) => {
      const ref = useRef(handler);
      ref.current = handler;
      useEffect(() => {
        titleClose.handlers.add(ref);
        return () => { titleClose.handlers.delete(ref); };
      }, []);
    },
  };
});
const closeTitlePanel = (wrote: boolean) =>
  act(() => {
    for (const handler of titleClose.handlers) handler.current({ wrote, titles: [] });
  });

const { api } = await import("../api");
const getLists = vi.mocked(api.getLists);
const getListItems = vi.mocked(api.getListItems);

const WATCHLIST: CatalogList = { id: "l-watch", name: "Watchlist", kind: "watchlist", itemCount: 1 };
const SCIFI: CatalogList = { id: "l-scifi", name: "Sci-Fi Night", kind: "custom", itemCount: 1 };

// The fingerprint of an order of films, as the page sends it with a reorder (#1394).
const filmsOrder = (...names: string[]) =>
  listOrderFingerprint(names.map((name) => ({ type: "movie", imdbId: `tt-${name.toLowerCase()}` })));

function itemIn(list: CatalogList, name: string): ListItemWithMeta {
  return {
    listId: list.id,
    type: "movie",
    imdbId: `tt-${name.toLowerCase()}`,
    addedAt: "2026-01-01T00:00:00.000Z",
    title: name,
    metadata: { name, poster: null, year: 2001, genres: [], rating: null },
  };
}

function LocationProbe() {
  const location = useLocation();
  const navigate = useNavigate();
  return (
    <>
      <p data-testid="search">{location.search}</p>
      <button type="button" onClick={() => navigate(-1)}>history back</button>
    </>
  );
}

function renderPage(initialEntry = "/lists") {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <ProfileProvider>
        <ToastProvider>
          <Routes>
            <Route
              path="/lists"
              element={
                <>
                  <ListsPage />
                  <LocationProbe />
                </>
              }
            />
          </Routes>
        </ToastProvider>
      </ProfileProvider>
    </MemoryRouter>
  );
}

const currentSearch = () => screen.getByTestId("search").textContent;

beforeEach(() => {
  getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI] });
  vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [] });
  vi.mocked(listMembersApi.getListMembers).mockResolvedValue({ members: [], available: [] });
  vi.mocked(api.getListUses).mockResolvedValue({ homeFolders: [], homeRow: false, stremioCatalog: false, shared: false });
  getListItems.mockImplementation(async (listId: string) => ({
    items: listId === WATCHLIST.id ? [itemIn(WATCHLIST, "Alien")] : [itemIn(SCIFI, "Solaris")],
  }));
});

describe("ListsPage after the title panel closes", () => {
  it("drops a title the panel took off the open list, and moves the list's count", async () => {
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    getListItems.mockResolvedValue({ items: [] });
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, itemCount: 0 }] });
    const listCalls = getLists.mock.calls.length;
    closeTitlePanel(true);

    await waitFor(() => expect(screen.queryByText("Solaris")).not.toBeInTheDocument());
    // The index's counts and covers, read again for when the reader goes back.
    expect(getLists.mock.calls.length).toBeGreaterThan(listCalls);
  });

  it("leaves the list alone when the panel only looked", async () => {
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    const itemCalls = getListItems.mock.calls.length;
    const listCalls = getLists.mock.calls.length;

    closeTitlePanel(false);

    expect(getListItems.mock.calls.length).toBe(itemCalls);
    expect(getLists.mock.calls.length).toBe(listCalls);
  });

  // The mount's read can still be out when a panel write asks again; landing
  // last, it would put back the count from before the write.
  it("keeps the newer lists answer when the mount's read lands after it", async () => {
    let resolveMount!: (value: { lists: CatalogList[] }) => void;
    getLists.mockReturnValueOnce(new Promise((resolve) => { resolveMount = resolve; }));
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, itemCount: 2 }] });
    renderPage();

    closeTitlePanel(true);
    const card = await screen.findByRole("button", { name: /^sci-fi night/i });
    await waitFor(() => expect(card).toHaveTextContent("2 titles"));

    await act(async () => {
      resolveMount({ lists: [WATCHLIST, SCIFI] });
    });
    expect(screen.getByRole("button", { name: /^sci-fi night/i })).toHaveTextContent("2 titles");
  });
});

describe("ListsPage selection in the URL", () => {
  // No list named is the index, not the first list: every list as a cover.
  it("shows every list on the index when the URL names none", async () => {
    renderPage();

    expect(await screen.findByRole("button", { name: /^sci-fi night/i })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /^watchlist/i })).toBeInTheDocument();
    expect(currentSearch()).toBe("");
    expect(getListItems).not.toHaveBeenCalled();
  });

  it("opens the list named in the URL", async () => {
    renderPage(`/lists?list=${SCIFI.id}`);

    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    expect(screen.queryByText("Alien")).not.toBeInTheDocument();
    expect(currentSearch()).toBe(`?list=${SCIFI.id}`);
  });

  it("puts opening a list in history, so Back returns to the index", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole("button", { name: /^sci-fi night/i }));
    await waitFor(() => expect(currentSearch()).toBe(`?list=${SCIFI.id}`));
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /history back/i }));

    await waitFor(() => expect(currentSearch()).toBe(""));
    expect(await screen.findByRole("button", { name: /^watchlist/i })).toBeInTheDocument();
  });

  it("goes back to the index after deleting the open list, without fetching it again", async () => {
    const user = userEvent.setup();
    vi.mocked(api.deleteList).mockResolvedValue(undefined as never);
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    getLists.mockImplementation(
      () => new Promise((resolve) => setTimeout(() => resolve({ lists: [WATCHLIST] }), 20))
    );
    getListItems.mockClear();
    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: /delete list/i }));
    await user.click(screen.getByRole("button", { name: /^delete$/i }));

    await waitFor(() => expect(currentSearch()).toBe(""));
    expect(vi.mocked(api.deleteList)).toHaveBeenCalledWith(SCIFI.id);
    await waitFor(() => expect(screen.queryByRole("button", { name: /^sci-fi night/i })).not.toBeInTheDocument());
    expect(screen.queryByText(/no longer exists/i)).not.toBeInTheDocument();
    expect(getListItems).not.toHaveBeenCalled();
  });

  // #997: none of these show on the list page, and all go with the list.
  it("says in the delete confirmation that the list is a TV row, fills Home folders, is a Stremio catalog and is shared", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getListUses).mockResolvedValue({
      homeFolders: ["Family › Movie night", "Kids › Weekend"],
      homeRow: true,
      stremioCatalog: true,
      shared: true,
    });
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: /delete list/i }));

    const also = await screen.findByRole("list", { name: "Also removed" });
    expect(vi.mocked(api.getListUses)).toHaveBeenCalledWith(SCIFI.id, expect.any(AbortSignal));
    expect(also).toHaveTextContent("Its row on the TV's Home goes too.");
    expect(also).toHaveTextContent('The Home folders "Family › Movie night", "Kids › Weekend" on the TV stop showing it.');
    expect(also).toHaveTextContent("Its catalog in Stremio goes too.");
    expect(also).toHaveTextContent("Its share link stops working");
  });

  it("says nothing more for a list used nowhere else", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: /delete list/i }));

    await waitFor(() => expect(vi.mocked(api.getListUses)).toHaveBeenCalled());
    expect(screen.getByText(/This will remove the list and all its items/)).toBeInTheDocument();
    expect(screen.queryByRole("list", { name: "Also removed" })).not.toBeInTheDocument();
  });

  it("doesn't call a list missing when it was the request that failed", async () => {
    getLists.mockRejectedValue(new Error("Network down"));
    renderPage(`/lists?list=${SCIFI.id}`);

    expect(await screen.findByText(/network down/i)).toBeInTheDocument();
    expect(screen.queryByText(/no longer exists/i)).not.toBeInTheDocument();
  });

  it("says so when the link points at a list that is gone", async () => {
    renderPage("/lists?list=l-deleted");

    expect(await screen.findByText(/no longer exists/i)).toBeInTheDocument();
    // Nothing was fetched for an ID the sidebar doesn't know.
    expect(getListItems).not.toHaveBeenCalled();
    expect(currentSearch()).toBe("?list=l-deleted");
  });
});

describe("ListsPage add-item modal", () => {
  const search = vi.mocked(api.search);
  const addToList = vi.mocked(api.addToList);

  const result = (name: string, type: "movie" | "series" = "movie") => ({
    imdbId: `tt-${name.toLowerCase()}`,
    type,
    name,
    year: 2001,
    poster: null,
    description: null,
    genres: [],
    rating: null,
    inWatchlist: false,
    lists: [],
  });

  // Scoped to the dialog: the list behind it renders its own buttons for the
  // same titles, so an unscoped query can match the page instead of the modal.
  const openModal = async (user: ReturnType<typeof userEvent.setup>) => {
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    await user.click(screen.getByRole("button", { name: "Add" }));
    const dialog = within(screen.getByRole("dialog"));
    await user.type(dialog.getByLabelText("Search films and shows"), "sol");
    return dialog;
  };

  beforeEach(() => {
    // "Solaris" is already in Sci-Fi Night per the shared fixture, so the same
    // title coming back from search is the already-added case.
    search.mockImplementation(async (type) =>
      type === "movie" ? [result("Solaris"), result("Sunshine")] : []
    );
    addToList.mockResolvedValue(undefined as never);
  });

  it("plays its exit before it leaves, on Escape as on the close button", async () => {
    const user = userEvent.setup();
    await openModal(user);

    await user.keyboard("{Escape}");

    // The dialog marks itself exiting and unmounts on the animationend, which
    // jsdom never raises — so this rides the hook's fallback timer.
    expect(screen.getByRole("dialog")).toHaveClass("overlay-exit");
    // Inert as well as pointer-events:none — a focused result button would
    // otherwise still add its title on an Enter pressed during the exit.
    expect(screen.getByRole("dialog")).toHaveAttribute("inert");
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument(), { timeout: 1000 });
  });

  it("searches both types at once, because the filter starts on All", async () => {
    const user = userEvent.setup();
    await openModal(user);

    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "sol", expect.any(AbortSignal)));
    expect(search).toHaveBeenCalledWith("series", "sol", expect.any(AbortSignal));
  });

  it("marks a title already in the list as added, and won't add it twice", async () => {
    const user = userEvent.setup();
    const dialog = await openModal(user);

    const alreadyAdded = await dialog.findByRole("button", { name: /Solaris/ });
    expect(alreadyAdded).toBeDisabled();
    expect(alreadyAdded).toHaveTextContent("Added");

    await user.click(alreadyAdded);
    expect(addToList).not.toHaveBeenCalled();
  });

  it("confirms an add with a toast and flips the row to Added", async () => {
    const user = userEvent.setup();
    const dialog = await openModal(user);

    const row = await dialog.findByRole("button", { name: /Sunshine/ });
    expect(row).not.toHaveTextContent("Added");

    await user.click(row);

    expect(await screen.findByText(/Added "Sunshine" to Sci-Fi Night/)).toBeInTheDocument();
    expect(addToList).toHaveBeenCalledWith(SCIFI.id, {
      type: "movie",
      imdbId: "tt-sunshine",
      title: "Sunshine",
    });
    await waitFor(() =>
      expect(dialog.getByRole("button", { name: /Sunshine/ })).toHaveTextContent("Added")
    );
  });

  it("says so when the add fails, rather than leaving the row looking untouched", async () => {
    const user = userEvent.setup();
    addToList.mockRejectedValue(new Error("list is full"));
    const dialog = await openModal(user);

    await user.click(await dialog.findByRole("button", { name: /Sunshine/ }));

    expect(await screen.findByText(/Couldn't add "Sunshine" \(list is full\)/)).toBeInTheDocument();
    expect(dialog.getByRole("button", { name: /Sunshine/ })).not.toHaveTextContent("Added");
  });

  it("ignores a slow search that lands after a newer one", async () => {
    const user = userEvent.setup();
    // The first search (two calls, since the filter starts on All) hangs until
    // released; the newer one resolves straight away. Whichever settles last
    // must not be what the user is left looking at.
    let releaseStale: () => void = () => {};
    const stalePending = new Promise<void>((resolve) => { releaseStale = resolve; });
    search
      .mockImplementationOnce(async () => { await stalePending; return [result("Stale Movie")]; })
      .mockImplementationOnce(async () => { await stalePending; return []; });

    const dialog = await openModal(user);
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));

    search.mockImplementation(async (type) => (type === "movie" ? [result("Sunshine")] : []));
    await user.type(dialog.getByLabelText("Search films and shows"), "ar");
    expect(await dialog.findByRole("button", { name: /Sunshine/ })).toBeInTheDocument();

    releaseStale();
    await stalePending;
    await waitFor(() => expect(dialog.getByRole("button", { name: /Sunshine/ })).toBeInTheDocument());
    expect(dialog.queryByRole("button", { name: /Stale Movie/ })).not.toBeInTheDocument();
  });

  // An add used to refetch the whole list behind the modal and swap the grid
  // for skeletons while it did: on a list of a few thousand titles, every add
  // downloaded all of them again and lost the scroll position.
  it("puts an added title into the grid without refetching the list", async () => {
    const user = userEvent.setup();
    const dialog = await openModal(user);
    expect(getListItems).toHaveBeenCalledTimes(1);

    await user.click(await dialog.findByRole("button", { name: /Sunshine/ }));
    await waitFor(() => expect(addToList).toHaveBeenCalled());
    await user.click(screen.getByRole("button", { name: "Close dialog" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument(), { timeout: 1000 });

    expect(await screen.findByRole("button", { name: "Open details for Sunshine" })).toBeInTheDocument();
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    expect(getListItems).toHaveBeenCalledTimes(1);
  });

  describe("ticking several (#1270)", () => {
    const addToListBulk = vi.mocked(api.addToListBulk);

    beforeEach(() => {
      addToListBulk.mockReset();
      addToListBulk.mockImplementation(async (_listId, items) => ({ added: items }));
    });

    it("adds two ticked titles with one bulk request, and puts them in the grid", async () => {
      const user = userEvent.setup();
      search.mockImplementation(async (type) =>
        type === "movie" ? [result("Solaris"), result("Sunshine"), result("Stalker")] : []
      );
      const dialog = await openModal(user);

      await user.click(await dialog.findByRole("checkbox", { name: "Select Sunshine" }));
      await user.click(dialog.getByRole("checkbox", { name: "Select Stalker" }));
      await user.click(dialog.getByRole("button", { name: "Add 2 titles" }));

      expect(await screen.findByText("Added 2 titles to Sci-Fi Night")).toBeInTheDocument();
      expect(addToListBulk).toHaveBeenCalledTimes(1);
      expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [
        { type: "movie", imdbId: "tt-sunshine", title: "Sunshine" },
        { type: "movie", imdbId: "tt-stalker", title: "Stalker" },
      ]);
      expect(addToList).not.toHaveBeenCalled();
      expect(dialog.getByRole("button", { name: /Sunshine/ })).toHaveTextContent("Added");
      expect(dialog.getByRole("checkbox", { name: "Select Sunshine" })).toBeDisabled();
      expect(dialog.queryByRole("button", { name: /^Add \d/ })).not.toBeInTheDocument();

      await user.click(screen.getByRole("button", { name: "Close dialog" }));
      await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument(), { timeout: 1000 });
      expect(screen.getByRole("button", { name: "Open details for Stalker" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Open details for Sunshine" })).toBeInTheDocument();
    });

    it("keeps what was ticked across searches", async () => {
      const user = userEvent.setup();
      const dialog = await openModal(user);
      await user.click(await dialog.findByRole("checkbox", { name: "Select Sunshine" }));

      search.mockImplementation(async (type) => (type === "movie" ? [result("Moon")] : []));
      const input = dialog.getByLabelText("Search films and shows");
      await user.clear(input);
      await user.type(input, "moon");
      await user.click(await dialog.findByRole("checkbox", { name: "Select Moon" }));
      await user.click(dialog.getByRole("button", { name: "Add 2 titles" }));

      await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
      expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [
        { type: "movie", imdbId: "tt-sunshine", title: "Sunshine" },
        { type: "movie", imdbId: "tt-moon", title: "Moon" },
      ]);
    });

    it("won't tick a title already in the list, and clears the ticks", async () => {
      const user = userEvent.setup();
      const dialog = await openModal(user);

      expect(await dialog.findByRole("checkbox", { name: "Select Solaris" })).toBeDisabled();
      await user.click(dialog.getByRole("checkbox", { name: "Select Sunshine" }));
      expect(dialog.getByRole("button", { name: "Add 1 title" })).toBeInTheDocument();

      await user.click(dialog.getByRole("button", { name: "Clear" }));
      expect(dialog.getByRole("checkbox", { name: "Select Sunshine" })).not.toBeChecked();
      expect(dialog.queryByRole("button", { name: "Add 1 title" })).not.toBeInTheDocument();
    });

    it("says how many went in and how many failed when a chunk fails", async () => {
      const user = userEvent.setup();
      addToListBulk.mockRejectedValue(new Error("list is full"));
      search.mockImplementation(async (type) => (type === "movie" ? [result("Sunshine"), result("Stalker")] : []));
      const dialog = await openModal(user);

      await user.click(await dialog.findByRole("checkbox", { name: "Select Sunshine" }));
      await user.click(dialog.getByRole("checkbox", { name: "Select Stalker" }));
      await user.click(dialog.getByRole("button", { name: "Add 2 titles" }));

      expect(await screen.findByText("Couldn't add 2 titles to Sci-Fi Night (list is full)")).toBeInTheDocument();
      // Still ticked, to try again.
      expect(dialog.getByRole("checkbox", { name: "Select Sunshine" })).toBeChecked();
    });
  });

  describe("pasting ids and links (#1271)", () => {
    const addToListBulk = vi.mocked(api.addToListBulk);
    const resolved = (line: string, imdbId: string, name: string, type: "movie" | "series" = "movie") => ({
      line,
      type,
      imdbId,
      name,
      year: 1999,
      poster: null,
    });

    beforeEach(() => {
      addToListBulk.mockReset();
      addToListBulk.mockImplementation(async (_listId, items) => ({ added: items }));
      sharedCopyApi.resolveReferences.mockReset();
    });

    const openPaste = async (user: ReturnType<typeof userEvent.setup>, text: string) => {
      const dialog = await openModal(user);
      await user.click(dialog.getByRole("button", { name: "Paste" }));
      const box = dialog.getByLabelText("IMDb ids or links, one per line");
      expect(box).toHaveFocus();
      await user.paste(text);
      return dialog;
    };

    it("shows what the lines resolved to, ticked, lists the junk line as skipped, and adds them in one request", async () => {
      sharedCopyApi.resolveReferences.mockResolvedValue({
        results: [
          resolved("tt0110912", "tt0110912", "Pulp Fiction"),
          resolved("https://www.imdb.com/title/tt0133093/", "tt0133093", "The Matrix"),
          resolved("https://www.themoviedb.org/tv/1399", "tt0944947", "Game of Thrones", "series"),
        ],
        skipped: [{ line: "Pulp Fiction", reason: "not recognised" }],
      });
      const user = userEvent.setup();
      const dialog = await openPaste(
        user,
        "tt0110912\nhttps://www.imdb.com/title/tt0133093/\n\nhttps://www.themoviedb.org/tv/1399\nPulp Fiction\n"
      );
      await user.click(dialog.getByRole("button", { name: "Find titles" }));

      expect(await dialog.findByRole("checkbox", { name: "Select Pulp Fiction" })).toBeChecked();
      expect(sharedCopyApi.resolveReferences).toHaveBeenCalledWith([
        "tt0110912",
        "https://www.imdb.com/title/tt0133093/",
        "https://www.themoviedb.org/tv/1399",
        "Pulp Fiction",
      ]);
      expect(dialog.getByRole("checkbox", { name: "Select The Matrix" })).toBeChecked();
      expect(dialog.getByRole("checkbox", { name: "Select Game of Thrones" })).toBeChecked();
      const skipped = within(dialog.getByRole("list", { name: "Skipped lines" }));
      expect(skipped.getAllByRole("listitem")).toHaveLength(1);
      expect(skipped.getByRole("listitem")).toHaveTextContent("Pulp Fiction· not recognised");

      await user.click(dialog.getByRole("button", { name: "Add 3 titles" }));

      expect(await screen.findByText("Added 3 titles to Sci-Fi Night")).toBeInTheDocument();
      expect(addToListBulk).toHaveBeenCalledTimes(1);
      expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [
        { type: "movie", imdbId: "tt0110912", title: "Pulp Fiction" },
        { type: "movie", imdbId: "tt0133093", title: "The Matrix" },
        { type: "series", imdbId: "tt0944947", title: "Game of Thrones" },
      ]);
    });

    it("leaves a title already in the list unticked, so it isn't added twice", async () => {
      sharedCopyApi.resolveReferences.mockResolvedValue({
        results: [resolved("tt-solaris", "tt-solaris", "Solaris"), resolved("tt-moon", "tt-moon", "Moon")],
        skipped: [],
      });
      const user = userEvent.setup();
      const dialog = await openPaste(user, "tt-solaris\ntt-moon");
      await user.click(dialog.getByRole("button", { name: "Find titles" }));

      const solaris = await dialog.findByRole("checkbox", { name: "Select Solaris" });
      expect(solaris).not.toBeChecked();
      expect(solaris).toBeDisabled();
      await user.click(dialog.getByRole("button", { name: "Add 1 title" }));

      await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
      expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [{ type: "movie", imdbId: "tt-moon", title: "Moon" }]);
    });

    it("refuses more than 100 lines with a message, without asking the server", async () => {
      const user = userEvent.setup();
      const many = Array.from({ length: 101 }, (_, i) => `tt${1000000 + i}`).join("\n");
      const dialog = await openPaste(user, many);
      await user.click(dialog.getByRole("button", { name: "Find titles" }));

      expect(dialog.getByRole("alert")).toHaveTextContent("That's 101 lines. Paste at most 100 at a time.");
      expect(sharedCopyApi.resolveReferences).not.toHaveBeenCalled();
    });
  });

  it("searches only the chosen type once the filter narrows", async () => {
    const user = userEvent.setup();
    const dialog = await openModal(user);
    await waitFor(() => expect(search).toHaveBeenCalledWith("series", "sol", expect.any(AbortSignal)));

    search.mockClear();
    await user.click(dialog.getByRole("button", { name: "Shows" }));

    await waitFor(() => expect(search).toHaveBeenCalledWith("series", "sol", expect.any(AbortSignal)));
    expect(search).not.toHaveBeenCalledWith("movie", "sol");
  });
});

describe("ListsPage index", () => {
  it("gives each list a cover and its description, and leaves out an empty collection", async () => {
    getLists.mockResolvedValue({
      lists: [
        WATCHLIST,
        { ...SCIFI, description: "Slow, strange, Russian", covers: ["https://image.tmdb.org/t/p/w342/a.jpg"] },
        { id: "l-coll", name: "Collection", kind: "collection", itemCount: 0 },
      ],
    });
    renderPage();

    const card = await screen.findByRole("button", { name: /^sci-fi night/i });
    expect(card).toHaveTextContent("Slow, strange, Russian");
    expect(card).toHaveTextContent("1 title");
    expect(screen.queryByRole("button", { name: /^collection/i })).not.toBeInTheDocument();
  });

  /*
   * "Collection" is the built-in list's default name, but the word also
   * names TV Home folders and TMDB franchises; what this list holds is
   * everything marked owned, so once it has something in it the card says
   * that instead (#991). A renamed name is the owner's and shows as given.
   */
  it("labels the collection card Owned once it has something in it", async () => {
    getLists.mockResolvedValue({
      lists: [WATCHLIST, { id: "l-coll", name: "Collection", kind: "collection", itemCount: 2 }],
    });
    renderPage();

    const card = await screen.findByRole("button", { name: /^owned/i });
    expect(card).toHaveTextContent("2 titles");
    expect(screen.queryByRole("button", { name: /^collection/i })).not.toBeInTheDocument();
  });

  /*
   * The duplicate hint needs the profile's lists, which the page already has
   * loaded — this pins down the wiring; the dialog's own test covers the
   * hint itself (#1000). The save stays allowed: the API permits duplicates.
   */
  it("warns, without blocking, when a new list's name matches one that exists", async () => {
    renderPage();

    await userEvent.click(await screen.findByRole("button", { name: "New list" }));
    await userEvent.type(screen.getByLabelText("Name"), "sci-fi night");

    expect(screen.getByText('You already have a list called "Sci-Fi Night".')).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Create" })).toBeEnabled();
  });

  it("makes a new list from a dialog, with a description, and opens it", async () => {
    const user = userEvent.setup();
    const created: CatalogList = { id: "l-new", name: "Tarkovsky", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: created });
    renderPage();

    await user.click(await screen.findByRole("button", { name: "New list" }));
    const dialog = within(screen.getByRole("dialog", { name: "New list" }));
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, created] });
    getListItems.mockResolvedValue({ items: [] });
    await user.type(dialog.getByLabelText("Name"), "Tarkovsky");
    await user.type(dialog.getByLabelText(/description/i), "All seven");
    await user.click(dialog.getByRole("button", { name: "Create" }));

    expect(api.createList).toHaveBeenCalledWith("Tarkovsky", "All seven");
    await waitFor(() => expect(currentSearch()).toBe("?list=l-new"));
  });

  /*
   * #1002: the fresh list goes in right away — it opens before the reload
   * lands, and it stays open when the reload after it fails, instead of
   * reading as "That list no longer exists".
   */
  it("opens a new list without waiting on the reload, and keeps it when that reload fails", async () => {
    const user = userEvent.setup();
    const created: CatalogList = { id: "l-fresh", name: "Slow Cinema", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: created });
    renderPage();
    await screen.findByText("Sci-Fi Night");
    const callsBefore = getLists.mock.calls.length;

    await user.click(screen.getByRole("button", { name: "New list" }));
    const dialog = within(screen.getByRole("dialog", { name: "New list" }));
    getListItems.mockResolvedValue({ items: [] });
    // The reload that follows the create fails: the list is already in.
    getLists.mockRejectedValueOnce(new Error("offline"));
    await user.type(dialog.getByLabelText("Name"), "Slow Cinema");
    await user.click(dialog.getByRole("button", { name: "Create" }));

    // Opened from the create response alone, without waiting on a reload.
    // waitFor, not a bare assert: the router commits the push in a transition,
    // so the search param can land a tick after click() resolves.
    await waitFor(() => expect(currentSearch()).toBe("?list=l-fresh"));
    expect(await screen.findByText("Slow Cinema")).toBeInTheDocument();
    // The reload fired, and its failure reads as an error, not as the new
    // list being gone.
    expect(getLists.mock.calls.length).toBeGreaterThan(callsBefore);
    expect(screen.queryByTitle("That list no longer exists")).not.toBeInTheDocument();
  });
});

describe("ListsPage arranging the lists (#1005)", () => {
  const HORROR: CatalogList = { id: "l-horror", name: "Horror", kind: "custom", itemCount: 2 };
  const DOCS: CatalogList = { id: "l-docs", name: "Docs", kind: "custom", itemCount: 3 };
  const cardNames = () =>
    screen.getAllByRole("button", { name: /title/ }).map((card) => card.querySelector("p")?.textContent);
  const arrangedNames = () =>
    screen.getAllByTestId("arrange-list").map((card) => card.querySelector("p")?.textContent);

  beforeEach(() => {
    // The server's order: the custom lists as arranged, ahead of the watchlist
    // (which is never arranged) — the page still leads with the watchlist.
    getLists.mockResolvedValue({ lists: [SCIFI, HORROR, DOCS, WATCHLIST] });
    vi.mocked(api.reorderLists).mockResolvedValue(undefined);
  });

  it("shows the watchlist first, then the custom lists in the server's order", async () => {
    renderPage();
    await screen.findByText("Horror");

    expect(cardNames()).toEqual(["Watchlist", "Sci-Fi Night", "Horror", "Docs"]);
  });

  it("moves a list with the arrows and saves the custom lists' order", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Horror");

    await user.click(screen.getByRole("button", { name: "Arrange lists" }));
    expect(arrangedNames()).toEqual(["Sci-Fi Night", "Horror", "Docs"]);
    await user.click(screen.getByRole("button", { name: "Move Docs up" }));
    await user.click(screen.getByRole("button", { name: "Move Docs up" }));
    getLists.mockResolvedValue({ lists: [DOCS, SCIFI, HORROR, WATCHLIST] });
    await user.click(screen.getByRole("button", { name: "Save order" }));

    expect(api.reorderLists).toHaveBeenCalledWith([DOCS.id, SCIFI.id, HORROR.id]);
    await waitFor(() => expect(cardNames()).toEqual(["Watchlist", "Docs", "Sci-Fi Night", "Horror"]));
    expect(await screen.findByText("Order saved")).toBeInTheDocument();
  });

  it("arranges by dragging one list onto another", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Horror");

    await user.click(screen.getByRole("button", { name: "Arrange lists" }));
    const [scifi, , docs] = screen.getAllByTestId("arrange-list");
    const dataTransfer = { setData: vi.fn(), effectAllowed: "" };
    fireEvent.dragStart(docs!, { dataTransfer });
    fireEvent.dragOver(scifi!, { dataTransfer });
    fireEvent.drop(scifi!, { dataTransfer });

    expect(arrangedNames()).toEqual(["Docs", "Sci-Fi Night", "Horror"]);
  });

  it("puts the order back and says so when the server refuses it", async () => {
    const user = userEvent.setup();
    vi.mocked(api.reorderLists).mockRejectedValue(new Error("nope"));
    renderPage();
    await screen.findByText("Horror");

    await user.click(screen.getByRole("button", { name: "Arrange lists" }));
    await user.click(screen.getByRole("button", { name: "Move Horror up" }));
    await user.click(screen.getByRole("button", { name: "Save order" }));

    expect(await screen.findByText("Couldn't save the order (nope)")).toBeInTheDocument();
    // Still arranging, with the arrangement kept so Save can go again.
    expect(arrangedNames()).toEqual(["Horror", "Sci-Fi Night", "Docs"]);
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(cardNames()).toEqual(["Watchlist", "Sci-Fi Night", "Horror", "Docs"]);
  });

  it("offers Arrange only with two or more lists of your own", async () => {
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI] });
    renderPage();
    await screen.findByText("Sci-Fi Night");

    expect(screen.queryByRole("button", { name: "Arrange lists" })).not.toBeInTheDocument();
  });
});

describe("ListsPage inside a list", () => {
  const removeFromListBulk = vi.mocked(api.removeFromListBulk);
  const addToListBulk = vi.mocked(api.addToListBulk);
  const reorderList = vi.mocked(api.reorderList);

  const three = () => ({
    items: [
      { ...itemIn(SCIFI, "Solaris"), addedAt: "2026-01-03T00:00:00.000Z" },
      { ...itemIn(SCIFI, "Stalker"), addedAt: "2026-01-02T00:00:00.000Z" },
      { ...itemIn(SCIFI, "Mirror"), addedAt: "2026-01-01T00:00:00.000Z" },
    ],
  });

  beforeEach(() => {
    window.localStorage.clear();
    // A list longer than one rendered page watches for its end; nothing here scrolls.
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        observe() {}
        unobserve() {}
        disconnect() {}
      }
    );
    getListItems.mockImplementation(async () => three());
    removeFromListBulk.mockImplementation(async (_listId, items) => ({ removed: items }));
    addToListBulk.mockImplementation(async (_listId, items) => ({ added: items }));
    reorderList.mockResolvedValue(undefined as never);
  });

  const titlesInOrder = () =>
    screen.getAllByRole("button", { name: /^Open details for/ }).map((el) => el.getAttribute("aria-label"));

  /*
   * The built-in collection is reachable by a direct link even while empty —
   * only the rail and the index hide the empty one — and once open, its
   * header says what it holds: everything marked owned, not the kind of
   * row it is (#991).
   */
  it("calls the open collection Owned in the header", async () => {
    getLists.mockResolvedValue({
      lists: [SCIFI, { id: "l-coll", name: "Collection", kind: "collection", itemCount: 3 }],
    });
    renderPage("/lists?list=l-coll");

    await screen.findByText("Owned");
    expect(screen.queryByRole("heading", { name: "Collection" })).not.toBeInTheDocument();
  });

  it("removes several titles in one call, and puts them back on Undo", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Solaris" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Mirror" }));
    await user.click(screen.getByRole("button", { name: "Remove" }));

    expect(removeFromListBulk).toHaveBeenCalledWith(SCIFI.id, [
      expect.objectContaining({ imdbId: "tt-solaris" }),
      expect.objectContaining({ imdbId: "tt-mirror" }),
    ]);
    expect(await screen.findByText("Removed 2 titles")).toBeInTheDocument();
    expect(screen.queryByText("Solaris")).not.toBeInTheDocument();
    expect(screen.getByText("Stalker")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
    // #1001: each title comes back with the addedAt it had, so the
    // recent-first sort reads the same after an undo as before.
    expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [
      { type: "movie", imdbId: "tt-solaris", title: "Solaris", addedAt: "2026-01-03T00:00:00.000Z" },
      { type: "movie", imdbId: "tt-mirror", title: "Mirror", addedAt: "2026-01-01T00:00:00.000Z" },
    ]);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();
  });

  /*
   * #1001: the undo of a removal restores what it would otherwise lose on an
   * arranged list — each title's addedAt, and the arrangement itself, so the
   * title comes back in its place instead of at the top.
   */
  it("puts an undone removal back with its addedAt and its place in an arranged list", async () => {
    getListItems.mockImplementation(async () => {
      const { items } = three();
      return {
        items: [
          { ...items[0]!, position: 0 },
          { ...items[1]!, position: 1 },
          { ...items[2]!, position: 2 },
        ],
      };
    });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    expect(titlesInOrder()).toEqual([
      "Open details for Solaris",
      "Open details for Stalker",
      "Open details for Mirror",
    ]);

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Mirror" }));
    await user.click(screen.getByRole("button", { name: "Remove" }));
    expect(await screen.findByText('Removed "Mirror"')).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
    expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [
      { type: "movie", imdbId: "tt-mirror", title: "Mirror", addedAt: "2026-01-01T00:00:00.000Z" },
    ]);
    // The arrangement as it was, computed before the removal, is put back.
    await waitFor(() =>
      expect(reorderList).toHaveBeenCalledWith(SCIFI.id, [
        expect.objectContaining({ imdbId: "tt-solaris" }),
        expect.objectContaining({ imdbId: "tt-stalker" }),
        expect.objectContaining({ imdbId: "tt-mirror" }),
      ])
    );

    expect(await screen.findByText("Mirror")).toBeInTheDocument();
    expect(titlesInOrder()).toEqual([
      "Open details for Solaris",
      "Open details for Stalker",
      "Open details for Mirror",
    ]);
  });

  it("removes a Select all of more than 500 titles in chunks the server accepts", async () => {
    const many = Array.from({ length: 1201 }, (_, i) => itemIn(SCIFI, `Film${i}`));
    getListItems.mockResolvedValue({ items: many });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film0");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("button", { name: "Select all" }));
    await user.click(screen.getByRole("button", { name: "Remove" }));

    await waitFor(() => expect(removeFromListBulk).toHaveBeenCalledTimes(3));
    expect(removeFromListBulk.mock.calls.map(([, items]) => items.length)).toEqual([500, 500, 201]);
    expect(await screen.findByText("Removed 1,201 titles")).toBeInTheDocument();
  });

  it("puts back the titles whose chunk failed, and offers Undo for the rest", async () => {
    const many = Array.from({ length: 600 }, (_, i) => itemIn(SCIFI, `Film${i}`));
    getListItems.mockResolvedValue({ items: many });
    removeFromListBulk
      .mockImplementationOnce(async (_listId, items) => ({ removed: items }))
      .mockRejectedValueOnce(new Error("slow down"));
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film0");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("button", { name: "Select all" }));
    await user.click(screen.getByRole("button", { name: "Remove" }));

    expect(await screen.findByText("Removed 500 titles; couldn't remove 100 (slow down)")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Undo" })).toBeInTheDocument();
  });

  it("puts every shown title in the selection with Select all", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("button", { name: "Select all" }));

    expect(screen.getByText("3 selected")).toBeInTheDocument();
    for (const box of screen.getAllByRole("checkbox")) expect(box).toBeChecked();
  });

  it("moves the selection to another list: into it first, then out of this one", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Stalker" }));
    await user.click(screen.getByRole("button", { name: "Move to…" }));
    await user.click(screen.getByRole("button", { name: "Watchlist" }));

    await waitFor(() =>
      expect(removeFromListBulk).toHaveBeenCalledWith(SCIFI.id, [expect.objectContaining({ imdbId: "tt-stalker" })])
    );
    expect(addToListBulk).toHaveBeenCalledWith(WATCHLIST.id, [{ type: "movie", imdbId: "tt-stalker", title: "Stalker" }]);
    expect(addToListBulk.mock.invocationCallOrder[0]!).toBeLessThan(removeFromListBulk.mock.invocationCallOrder[0]!);
    expect(await screen.findByText("Moved 1 title to Watchlist")).toBeInTheDocument();
    expect(screen.queryByText("Stalker")).not.toBeInTheDocument();
  });

  it("copies the selection to another list with one bulk call, and leaves it in this one (#1272)", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Stalker" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Mirror" }));
    await user.click(screen.getByRole("button", { name: "Copy to…" }));
    await user.click(screen.getByRole("button", { name: "Watchlist" }));

    expect(await screen.findByText("Copied 2 titles to Watchlist")).toBeInTheDocument();
    expect(addToListBulk).toHaveBeenCalledTimes(1);
    expect(addToListBulk).toHaveBeenCalledWith(WATCHLIST.id, [
      { type: "movie", imdbId: "tt-stalker", title: "Stalker" },
      { type: "movie", imdbId: "tt-mirror", title: "Mirror" },
    ]);
    expect(removeFromListBulk).not.toHaveBeenCalled();
    expect(screen.getByText("Stalker")).toBeInTheDocument();
    expect(screen.getByText("Mirror")).toBeInTheDocument();
    // Select mode is over.
    expect(screen.queryByRole("checkbox", { name: "Select Stalker" })).not.toBeInTheDocument();
  });

  it("says so when the copy fails, and keeps the selection", async () => {
    const user = userEvent.setup();
    addToListBulk.mockRejectedValue(new Error("server down"));
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: "Select Stalker" }));
    await user.click(screen.getByRole("button", { name: "Copy to…" }));
    await user.click(screen.getByRole("button", { name: "Watchlist" }));

    expect(await screen.findByText("Couldn't copy to Watchlist (server down)")).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "Select Stalker" })).toBeChecked();
  });

  describe("Mark watched (#1273)", () => {
    const logWatch = vi.mocked(api.logWatch);
    const getWatchedTitles = vi.mocked(api.getWatchedTitles);

    beforeEach(() => {
      logWatch.mockReset();
      logWatch.mockResolvedValue({ watchEvent: { id: "w1" } });
      getWatchedTitles.mockReset();
      getWatchedTitles.mockResolvedValue({ movies: ["tt-stalker"], series: [] });
      getListItems.mockImplementation(async () => ({
        items: [...three().items, { ...itemIn(SCIFI, "Dark"), type: "series" as const, addedAt: "2025-12-31T00:00:00.000Z" }],
      }));
    });

    it("logs each unwatched film once with its date unknown, and counts what it skipped", async () => {
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      await user.click(screen.getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("button", { name: "Select all" }));
      await user.click(screen.getByRole("button", { name: "Mark watched" }));

      expect(await screen.findByText("Marked 2 films watched · 1 show skipped · 1 already watched")).toBeInTheDocument();
      expect(logWatch).toHaveBeenCalledTimes(2);
      expect(logWatch).toHaveBeenCalledWith(
        expect.objectContaining({ type: "movie", imdbId: "tt-solaris", dateUnknown: true, watchedAt: expect.any(String) })
      );
      expect(logWatch).toHaveBeenCalledWith(expect.objectContaining({ type: "movie", imdbId: "tt-mirror", dateUnknown: true }));
      expect(logWatch).not.toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt-stalker" }));
      expect(logWatch).not.toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt-dark" }));
      // Select mode is over, and the list is unchanged.
      expect(screen.queryByRole("checkbox", { name: "Select Solaris" })).not.toBeInTheDocument();
      expect(screen.getByText("Solaris")).toBeInTheDocument();
    });

    it("stops at the first failure and says how many were logged, keeping the selection", async () => {
      logWatch.mockResolvedValueOnce({ watchEvent: { id: "w1" } }).mockRejectedValueOnce(new Error("slow down"));
      getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      await user.click(screen.getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("button", { name: "Select all" }));
      await user.click(screen.getByRole("button", { name: "Mark watched" }));

      expect(
        await screen.findByText("Marked 1 of 3 films watched; couldn't mark the rest (slow down) · 1 show skipped")
      ).toBeInTheDocument();
      expect(logWatch).toHaveBeenCalledTimes(2);
      expect(screen.getByRole("checkbox", { name: "Select Solaris" })).toBeChecked();
    });

    it("counts a write queued offline as logged and carries on, so a retry can't log it twice", async () => {
      logWatch.mockRejectedValueOnce(new OfflineWriteQueuedError());
      getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      await user.click(screen.getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("button", { name: "Select all" }));
      await user.click(screen.getByRole("button", { name: "Mark watched" }));

      expect(await screen.findByText("Marked 3 films watched · 1 show skipped")).toBeInTheDocument();
      expect(logWatch).toHaveBeenCalledTimes(3);
      expect(screen.queryByRole("checkbox", { name: "Select Solaris" })).not.toBeInTheDocument();
    });

    it("stops logging when the profile changes mid-run, so no film lands on the other profile", async () => {
      const { runtimeConfig } = await import("../api/runtime");
      getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
      const before = runtimeConfig.getProfileId();
      // The first write is in flight when the switch happens.
      logWatch.mockImplementationOnce(async () => {
        runtimeConfig.setProfileId("p-someone-else");
        return { watchEvent: { id: "w1" } };
      });
      try {
        const user = userEvent.setup();
        renderPage(`/lists?list=${SCIFI.id}`);
        await screen.findByText("Solaris");

        await user.click(screen.getByRole("button", { name: "Select" }));
        await user.click(screen.getByRole("button", { name: "Select all" }));
        await user.click(screen.getByRole("button", { name: "Mark watched" }));

        await waitFor(() => expect(logWatch).toHaveBeenCalledTimes(1));
        // Long enough for the next write to go out, had the loop kept on.
        await act(async () => {
          await new Promise((resolve) => setTimeout(resolve, 50));
        });
        expect(logWatch).toHaveBeenCalledTimes(1);
      } finally {
        if (before) runtimeConfig.setProfileId(before);
        else runtimeConfig.clearProfileId();
      }
    });

    it("is disabled with nothing selected", async () => {
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      await user.click(screen.getByRole("button", { name: "Select" }));

      expect(screen.getByRole("button", { name: "Mark watched" })).toBeDisabled();
    });

    it("on the watchlist, reloads it so the films the server took off it leave", async () => {
      getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
      getListItems.mockImplementation(async () => ({ items: [itemIn(WATCHLIST, "Alien")] }));
      const user = userEvent.setup();
      renderPage(`/lists?list=${WATCHLIST.id}`);
      await screen.findByText("Alien");

      await user.click(screen.getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("checkbox", { name: "Select Alien" }));
      getListItems.mockImplementation(async () => ({ items: [] }));
      await user.click(screen.getByRole("button", { name: "Mark watched" }));

      expect(await screen.findByText("Marked 1 film watched")).toBeInTheDocument();
      expect(logWatch).toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt-alien", dateUnknown: true }));
      await waitFor(() => expect(screen.queryByText("Alien")).not.toBeInTheDocument());
    });
  });

  describe("range selection (#1272)", () => {
    const five = ["Alpha", "Bravo", "Charlie", "Delta", "Echo"];

    beforeEach(() => {
      // Newest first in My order: Alpha, Bravo, Charlie, Delta, Echo.
      getListItems.mockImplementation(async () => ({
        items: five.map((name, index) => ({ ...itemIn(SCIFI, name), addedAt: `2026-01-0${9 - index}T00:00:00.000Z` })),
      }));
    });

    const checked = () =>
      screen
        .getAllByRole("checkbox")
        .filter((box) => (box as HTMLInputElement).checked)
        .map((box) => box.getAttribute("aria-label"));

    it("selects the 2nd to the 5th with a click and a Shift-click", async () => {
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Alpha");
      await user.click(screen.getByRole("button", { name: "Select" }));

      await user.click(screen.getByRole("checkbox", { name: "Select Bravo" }));
      await user.keyboard("{Shift>}");
      await user.click(screen.getByRole("checkbox", { name: "Select Echo" }));
      await user.keyboard("{/Shift}");

      expect(checked()).toEqual(["Select Bravo", "Select Charlie", "Select Delta", "Select Echo"]);
      expect(screen.getByText("4 selected")).toBeInTheDocument();
    });

    it("follows the order shown, and clears a range when the anchor was cleared", async () => {
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Alpha");
      // Name, reversed: Echo, Delta, Charlie, Bravo, Alpha.
      await user.selectOptions(screen.getByLabelText("Sort by"), "name");
      await user.click(screen.getByRole("button", { name: "Reverse order" }));
      await user.click(screen.getByRole("button", { name: "Select" }));

      await user.click(screen.getByRole("button", { name: "Select all" }));
      await user.click(screen.getByRole("checkbox", { name: "Select Delta" }));
      await user.keyboard("{Shift>}");
      await user.click(screen.getByRole("checkbox", { name: "Select Bravo" }));
      await user.keyboard("{/Shift}");

      expect(checked()).toEqual(["Select Echo", "Select Alpha"]);
    });

    it("extends with Shift+Space on the focused box", async () => {
      const user = userEvent.setup();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Alpha");
      await user.click(screen.getByRole("button", { name: "Select" }));

      await user.click(screen.getByRole("checkbox", { name: "Select Alpha" }));
      screen.getByRole("checkbox", { name: "Select Charlie" }).focus();
      await user.keyboard("{Shift>} {/Shift}");

      expect(checked()).toEqual(["Select Alpha", "Select Bravo", "Select Charlie"]);
    });
  });

  it("arranges the list with the move buttons and saves the order", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    // Never arranged: "My order" is newest first.
    expect(titlesInOrder()).toEqual(["Open details for Solaris", "Open details for Stalker", "Open details for Mirror"]);

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    await user.click(screen.getByRole("button", { name: "Move Mirror up" }));
    await user.click(screen.getByRole("button", { name: "Save order" }));

    // Only the stretch that moved, from where it starts, with that stretch
    // as it was loaded so a newer arrangement isn't undone (#1394).
    expect(reorderList).toHaveBeenCalledWith(
      SCIFI.id,
      [expect.objectContaining({ imdbId: "tt-mirror" }), expect.objectContaining({ imdbId: "tt-stalker" })],
      { from: 1, expected: filmsOrder("Stalker", "Mirror") }
    );
    await waitFor(() =>
      expect(titlesInOrder()).toEqual(["Open details for Solaris", "Open details for Mirror", "Open details for Stalker"])
    );
  });

  // #996: a title removed on another device no longer loses the arrangement.
  it("carries the arrangement over to the list as it now is when it changed elsewhere", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    expect(screen.getByRole("button", { name: "Add" })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Move Mirror up" }));
    await user.click(screen.getByRole("button", { name: "Move Mirror up" }));
    reorderList.mockRejectedValueOnce(new ApiError("The list changed; reload it and arrange again", 409));
    // Stalker was removed on another device.
    getListItems.mockImplementation(async () => ({ items: three().items.filter((item) => item.imdbId !== "tt-stalker") }));
    await user.click(screen.getByRole("button", { name: "Save order" }));

    expect(await screen.findByText(/your arrangement is kept/i)).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: /^Reorder / }).map((el) => el.getAttribute("aria-label"))).toEqual([
      "Reorder Mirror",
      "Reorder Solaris",
    ]);

    reorderList.mockClear();
    await user.click(screen.getByRole("button", { name: "Save order" }));
    expect(reorderList).toHaveBeenCalledWith(
      SCIFI.id,
      [expect.objectContaining({ imdbId: "tt-mirror" }), expect.objectContaining({ imdbId: "tt-solaris" })],
      { from: 0, expected: filmsOrder("Solaris", "Mirror") }
    );
  });

  // #1394: a quiet reload while arranging doesn't move the order the save is
  // checked against, so another tab's newer order still makes it conflict.
  it("checks a save against the order arranging started from, not one a quiet reload brought in", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    // Another tab arranges Mirror first; a title panel closing reloads this one quietly.
    const theirs = ["tt-mirror", "tt-solaris", "tt-stalker"];
    getListItems.mockClear();
    getListItems.mockImplementation(async () => ({
      items: three().items.map((item) => ({ ...item, position: theirs.indexOf(item.imdbId) })),
    }));
    closeTitlePanel(true);
    await waitFor(() => expect(getListItems).toHaveBeenCalled());
    await user.click(screen.getByRole("button", { name: "Move Mirror up" }));
    await user.click(screen.getByRole("button", { name: "Save order" }));

    // Diffed and fingerprinted against Solaris, Stalker, Mirror, the order
    // arranging started from, so the server sees it's stale and refuses it.
    expect(reorderList).toHaveBeenCalledWith(
      SCIFI.id,
      [expect.objectContaining({ imdbId: "tt-mirror" }), expect.objectContaining({ imdbId: "tt-stalker" })],
      { from: 1, expected: filmsOrder("Stalker", "Mirror") }
    );
  });

  it("keeps a row picked up from the keyboard focused when End sends it past the rendered rows", async () => {
    const many = Array.from({ length: 100 }, (_, i) => itemIn(SCIFI, `Film${i}`));
    getListItems.mockResolvedValue({ items: many });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film0");

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    const grip = screen.getByRole("button", { name: "Reorder Film0" });
    grip.focus();
    await user.keyboard(" ");
    await user.keyboard("{End}");
    expect(screen.getByRole("button", { name: "Reorder Film0" })).toHaveFocus();
    expect(await screen.findByText(/Film0, position 100 of 100/)).toBeInTheDocument();

    await user.keyboard("{Escape}");
    expect(await screen.findByText(/Film0 is back at position 1 of 100/)).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: /^Reorder Film/ })[0]).toHaveAccessibleName("Reorder Film0");
    expect(screen.getByRole("button", { name: "Reorder Film0" })).toHaveFocus();
  });

  it("keeps a row moved past the rendered rows focused after Space puts it down", async () => {
    const many = Array.from({ length: 100 }, (_, i) => itemIn(SCIFI, `Film${i}`));
    getListItems.mockResolvedValue({ items: many });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film0");

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    screen.getByRole("button", { name: "Reorder Film0" }).focus();
    await user.keyboard(" ");
    await user.keyboard("{End}");
    await user.keyboard(" ");

    expect(await screen.findByText(/Film0 put down at position 100 of 100/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Reorder Film0" })).toHaveFocus();
  });

  it("arranges the list by dragging a card onto another", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Reorder" }));
    const card = (label: string) => screen.getByRole("button", { name: `Move ${label} up` }).closest<HTMLElement>('[draggable="true"]')!;
    const dataTransfer = { setData: vi.fn(), effectAllowed: "" };
    const mirror = card("Mirror");
    const solaris = card("Solaris");
    fireEvent.dragStart(mirror, { dataTransfer });
    fireEvent.dragOver(solaris, { dataTransfer });
    fireEvent.drop(solaris, { dataTransfer });
    await user.click(screen.getByRole("button", { name: "Save order" }));

    expect(reorderList).toHaveBeenCalledWith(
      SCIFI.id,
      [
        expect.objectContaining({ imdbId: "tt-mirror" }),
        expect.objectContaining({ imdbId: "tt-solaris" }),
        expect.objectContaining({ imdbId: "tt-stalker" }),
      ],
      { from: 0, expected: filmsOrder("Solaris", "Stalker", "Mirror") }
    );
  });

  it("follows the saved positions in My order", async () => {
    getListItems.mockImplementation(async () => {
      const { items } = three();
      return { items: [{ ...items[0]!, position: 2 }, { ...items[1]!, position: 0 }, { ...items[2]!, position: 1 }] };
    });
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    expect(titlesInOrder()).toEqual(["Open details for Stalker", "Open details for Mirror", "Open details for Solaris"]);
  });

  // #1190: the sort is the list's, so the TV and every other browser get it.
  it("saves the sort on the list, and opens in the list's own sort", async () => {
    const user = userEvent.setup();
    vi.mocked(api.updateList).mockResolvedValue({ list: { ...SCIFI, sortMode: "name" } });
    const first = renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.selectOptions(screen.getByLabelText("Sort by"), "name");
    expect(titlesInOrder()).toEqual(["Open details for Mirror", "Open details for Solaris", "Open details for Stalker"]);
    expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, { sortMode: "name" });
    first.unmount();

    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, sortMode: "name" }] });
    writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, { ...SCIFI, sortMode: "name" }]);
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    expect(screen.getByLabelText("Sort by")).toHaveValue("name");
    expect(titlesInOrder()).toEqual(["Open details for Mirror", "Open details for Solaris", "Open details for Stalker"]);
  });

  it("puts the sort back and says so when the server refuses it", async () => {
    const user = userEvent.setup();
    vi.mocked(api.updateList).mockRejectedValue(new Error("offline"));
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.selectOptions(screen.getByLabelText("Sort by"), "name");

    expect(await screen.findByText(/couldn't save the sort/i)).toBeInTheDocument();
    expect(screen.getByLabelText("Sort by")).toHaveValue("manual");
  });

  it("carries a sort this browser kept for the list over to the list, once", async () => {
    vi.mocked(api.updateList).mockResolvedValue({ list: { ...SCIFI, sortMode: "year" } });
    window.localStorage.setItem(`fetch:list-sort:${SCIFI.id}`, "year");
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, sortMode: "manual" }] });
    writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, { ...SCIFI, sortMode: "manual" }]);
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    expect(screen.getByLabelText("Sort by")).toHaveValue("year");
    await waitFor(() => expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, { sortMode: "year" }));
    expect(window.localStorage.getItem(`fetch:list-sort:${SCIFI.id}`)).toBeNull();
  });

  // #1266: the direction is this browser's, per list, and never sent to the server.
  it("reverses Name and Year with the direction toggle, and remembers it per list", async () => {
    const user = userEvent.setup();
    getListItems.mockImplementation(async () => {
      const { items } = three();
      return {
        items: [
          { ...items[0]!, metadata: { ...items[0]!.metadata!, year: 1972 } },
          { ...items[1]!, metadata: { ...items[1]!.metadata!, year: 1979 } },
          { ...items[2]!, metadata: { ...items[2]!.metadata!, year: 1975 } },
        ],
      };
    });
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, sortMode: "name" }] });
    writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, { ...SCIFI, sortMode: "name" }]);
    vi.mocked(api.updateList).mockResolvedValue({ list: { ...SCIFI, sortMode: "year" } });
    const first = renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    expect(titlesInOrder()).toEqual(["Open details for Mirror", "Open details for Solaris", "Open details for Stalker"]);

    const toggle = screen.getByRole("button", { name: "Reverse order" });
    expect(toggle).toHaveAttribute("aria-pressed", "false");
    await user.click(toggle);
    expect(toggle).toHaveAttribute("aria-pressed", "true");
    expect(titlesInOrder()).toEqual(["Open details for Stalker", "Open details for Solaris", "Open details for Mirror"]);
    expect(api.updateList).not.toHaveBeenCalled();

    // The direction stays when the key changes: Year, oldest first.
    await user.selectOptions(screen.getByLabelText("Sort by"), "year");
    expect(titlesInOrder()).toEqual(["Open details for Solaris", "Open details for Mirror", "Open details for Stalker"]);
    expect(api.updateList).toHaveBeenCalledTimes(1);
    first.unmount();

    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, sortMode: "year" }] });
    writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, { ...SCIFI, sortMode: "year" }]);
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    expect(screen.getByRole("button", { name: "Reverse order" })).toHaveAttribute("aria-pressed", "true");
    expect(titlesInOrder()).toEqual(["Open details for Solaris", "Open details for Mirror", "Open details for Stalker"]);

    await user.click(screen.getByRole("button", { name: "Reverse order" }));
    expect(titlesInOrder()).toEqual(["Open details for Stalker", "Open details for Mirror", "Open details for Solaris"]);
    expect(window.localStorage.getItem(`fetch:list-sort-dir:${SCIFI.id}`)).toBeNull();
  });

  it("offers no direction toggle in My order", async () => {
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    expect(screen.getByLabelText("Sort by")).toHaveValue("manual");
    expect(screen.queryByRole("button", { name: "Reverse order" })).not.toBeInTheDocument();
  });

  it("saves a description from the edit dialog", async () => {
    const user = userEvent.setup();
    vi.mocked(api.updateList).mockResolvedValue({ list: SCIFI });
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Edit list details" }));
    const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
    await user.type(dialog.getByLabelText(/description/i), "Three films");
    await user.click(dialog.getByRole("button", { name: "Save" }));

    expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, { name: "Sci-Fi Night", description: "Three films" });
  });

  describe("ranked lists (#1268)", () => {
    const ranks = () => screen.queryAllByTestId("rank-badge").map((badge) => badge.textContent);
    const rankedList = (over: Partial<CatalogList> = {}) => {
      const ranked = { ...SCIFI, sortMode: "manual" as const, ranked: true, ...over };
      getLists.mockResolvedValue({ lists: [WATCHLIST, ranked] });
      writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, ranked]);
    };

    it("turns ranking on from the edit dialog", async () => {
      const user = userEvent.setup();
      vi.mocked(api.updateList).mockResolvedValue({ list: { ...SCIFI, ranked: true } });
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      await user.click(screen.getByRole("button", { name: "Edit list details" }));
      const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
      const box = dialog.getByRole("checkbox", { name: /ranked list/i });
      expect(box).not.toBeChecked();
      await user.click(box);
      await user.click(dialog.getByRole("button", { name: "Save" }));

      expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, { name: "Sci-Fi Night", description: "", ranked: true });
    });

    it("numbers the titles in My order, and not in another sort or a search", async () => {
      const user = userEvent.setup();
      vi.mocked(api.updateList).mockResolvedValue({ list: { ...SCIFI, sortMode: "name" } });
      rankedList();
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      expect(titlesInOrder()).toEqual(["Open details for Solaris", "Open details for Stalker", "Open details for Mirror"]);
      expect(ranks()).toEqual(["1", "2", "3"]);
      expect(screen.getByRole("img", { name: "Number 1" })).toBeInTheDocument();

      await user.type(screen.getByLabelText("Search within list"), "st");
      expect(ranks()).toEqual([]);
      await user.clear(screen.getByLabelText("Search within list"));
      expect(ranks()).toEqual(["1", "2", "3"]);

      await user.selectOptions(screen.getByLabelText("Sort by"), "name");
      expect(ranks()).toEqual([]);
    });

    it("draws no numbers on a list that isn't ranked", async () => {
      rankedList({ ranked: false });
      renderPage(`/lists?list=${SCIFI.id}`);
      await screen.findByText("Solaris");

      expect(ranks()).toEqual([]);
    });
  });
});

describe("ListsPage cover and backdrop (#1006)", () => {
  const POSTER = "https://image.tmdb.org/t/p/w500/solaris.jpg";
  const OTHER_POSTER = "https://image.tmdb.org/t/p/w500/stalker.jpg";
  const BACKDROP = "https://image.tmdb.org/t/p/original/solaris-bg.jpg";

  beforeEach(() => {
    vi.mocked(api.getListArt).mockResolvedValue({
      posters: [
        { url: POSTER, name: "Solaris" },
        { url: OTHER_POSTER, name: "Stalker" },
      ],
      backdrops: [{ url: BACKDROP, name: "Solaris" }],
    });
    vi.mocked(api.updateList).mockResolvedValue({ list: SCIFI });
  });

  it("shows a chosen cover as one poster on the index, and the 2×2 otherwise", async () => {
    getLists.mockResolvedValue({
      lists: [
        { ...WATCHLIST, covers: ["https://image.tmdb.org/t/p/w342/a.jpg"] },
        { ...SCIFI, covers: ["https://image.tmdb.org/t/p/w342/b.jpg"], coverUrl: POSTER },
      ],
    });
    renderPage();

    const chosen = await screen.findByRole("button", { name: /^sci-fi night/i });
    expect(within(chosen).getByTestId("list-cover-chosen").querySelector("img")?.getAttribute("src")).toContain("solaris.jpg");
    const automatic = screen.getByRole("button", { name: /^watchlist/i });
    expect(within(automatic).queryByTestId("list-cover-chosen")).not.toBeInTheDocument();
    expect(automatic.querySelector(".grid-cols-2")).toBeInTheDocument();
  });

  it("draws a chosen backdrop behind the list's header, and none without one", async () => {
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, backdropUrl: BACKDROP }] });
    const { unmount } = renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    expect(screen.getByTestId("list-backdrop").querySelector("img")?.getAttribute("src")).toContain("solaris-bg.jpg");
    unmount();

    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI] });
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("Alien");
    expect(screen.queryByTestId("list-backdrop")).not.toBeInTheDocument();
  });

  it("picks a member's poster as the cover and its background as the backdrop", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Edit list details" }));
    const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
    const cover = within(dialog.getByRole("group", { name: "Cover" }));
    expect(await cover.findByRole("radio", { name: "Automatic" })).toBeChecked();
    await user.click(cover.getByRole("radio", { name: "Poster of Stalker" }));
    await user.click(within(dialog.getByRole("group", { name: "Backdrop" })).getByRole("radio", { name: "Backdrop of Solaris" }));
    await user.click(dialog.getByRole("button", { name: "Save" }));

    expect(api.getListArt).toHaveBeenCalledWith(SCIFI.id, expect.any(AbortSignal));
    expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, {
      name: "Sci-Fi Night",
      description: "",
      coverUrl: OTHER_POSTER,
      backdropUrl: BACKDROP,
    });
  });

  it("goes back to the automatic cover, sending only what changed", async () => {
    const user = userEvent.setup();
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, coverUrl: POSTER, backdropUrl: BACKDROP }] });
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "Edit list details" }));
    const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
    const cover = within(dialog.getByRole("group", { name: "Cover" }));
    expect(await cover.findByRole("radio", { name: "Poster of Solaris" })).toBeChecked();
    await user.click(cover.getByRole("radio", { name: "Automatic" }));
    await user.click(dialog.getByRole("button", { name: "Save" }));

    // The backdrop is unchanged, so it isn't sent to be checked again.
    expect(api.updateList).toHaveBeenCalledWith(SCIFI.id, { name: "Sci-Fi Night", description: "", coverUrl: null });
  });
});

describe("ListsPage on the TV", () => {
  it("badges each card with where the list also is, from the one lists request", async () => {
    getLists.mockResolvedValue({
      lists: [
        WATCHLIST,
        {
          ...SCIFI,
          sharePath: "/shared/lists/x",
          link: { provider: "trakt", remoteId: "1", remoteName: "Sci-Fi", lastSyncedAt: null, lastError: null },
          onTvHome: true,
          stremioCatalog: true,
        },
      ],
    });
    renderPage();

    const card = await screen.findByRole("button", { name: /^sci-fi night/i });
    for (const badge of ["Shared", "Trakt", "TV Home", "Stremio"]) expect(within(card).getByText(badge)).toBeInTheDocument();
    const watchlist = screen.getByRole("button", { name: /^watchlist/i });
    expect(within(watchlist).queryByText("TV Home")).not.toBeInTheDocument();
    expect(getLists).toHaveBeenCalledTimes(1);
  });

  it("asks again when the sidebar's summary, which has no badges, filled the cache", async () => {
    writeCache(looseCacheKey(cacheKeys.listsAll), [WATCHLIST, SCIFI]);
    getLists.mockResolvedValue({ lists: [{ ...WATCHLIST, onTvHome: false }, { ...SCIFI, onTvHome: true }] });
    renderPage();

    const card = await screen.findByRole("button", { name: /^sci-fi night/i });
    expect(await within(card).findByText("TV Home")).toBeInTheDocument();
    expect(getLists).toHaveBeenCalledTimes(1);
  });

  it("sets the Stremio switch from the newest reload when another reload replaced its own", async () => {
    vi.mocked(api.getCollections).mockResolvedValue({ collections: [], version: 1, updatedAt: "2026-01-01T00:00:00.000Z" });
    vi.mocked(api.getAddonConfig).mockResolvedValue({ config: { enabledCatalogs: [] }, availableCatalogs: [], availableLists: [], aiConfigured: false });
    vi.mocked(api.updateAddonConfig).mockImplementation(async (enabledCatalogs) => ({ config: { enabledCatalogs } }) as never);
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, stremioCatalog: false, onTvHome: false }] });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await user.click(await screen.findByRole("button", { name: "Show on TV" }));
    const stremio = await screen.findByRole("switch", { name: "Stremio catalog" });

    // The reload the toggle asks for is slow; a title panel closing asks again meanwhile.
    let finishOwn: () => void = () => {};
    const fresh = { lists: [WATCHLIST, { ...SCIFI, stremioCatalog: false, onTvHome: false }] };
    getLists.mockImplementationOnce(() => new Promise((resolve) => (finishOwn = () => resolve(fresh))));
    await user.click(stremio);
    await waitFor(() => expect(stremio).toBeChecked());
    closeTitlePanel(true);

    // The newer reload read the server after another device took the list out again. The replaced
    // reload answers with its outcome, so the switch takes the server's answer.
    await act(async () => finishOwn());
    await waitFor(() => expect(stremio).not.toBeChecked());
  });

  it("sets the Stremio switch from a later full reload when its own reload failed", async () => {
    vi.mocked(api.getCollections).mockResolvedValue({ collections: [], version: 1, updatedAt: "2026-01-01T00:00:00.000Z" });
    vi.mocked(api.getAddonConfig).mockResolvedValue({ config: { enabledCatalogs: [] }, availableCatalogs: [], availableLists: [], aiConfigured: false });
    vi.mocked(api.updateAddonConfig).mockImplementation(async (enabledCatalogs) => ({ config: { enabledCatalogs } }) as never);
    getLists.mockResolvedValue({ lists: [WATCHLIST, { ...SCIFI, stremioCatalog: false, onTvHome: false }] });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await user.click(await screen.findByRole("button", { name: "Show on TV" }));
    const stremio = await screen.findByRole("switch", { name: "Stremio catalog" });

    getLists.mockRejectedValueOnce(new Error("offline"));
    await user.click(stremio);
    await waitFor(() => expect(stremio).toBeChecked());
    await waitFor(() => expect(getLists).toHaveBeenCalledTimes(2));

    // A later reload, from somewhere else, reads the server after another device took it out.
    closeTitlePanel(true);
    await waitFor(() => expect(stremio).not.toBeChecked());
  });

  it("offers Show on TV on a list you made, not on the watchlist", async () => {
    renderPage(`/lists?list=${SCIFI.id}`);
    expect(await screen.findByRole("button", { name: "Show on TV" })).toHaveAttribute("aria-expanded", "false");

    renderPage(`/lists?list=${WATCHLIST.id}`);
    expect(await screen.findAllByText("Alien")).not.toHaveLength(0);
    expect(screen.getAllByRole("button", { name: "Show on TV" })).toHaveLength(1);
  });
});

// #1258: the shared page's "Copy to my Fetch" lands here.
// #1263: and "Duplicate" goes through the same client.
const sharedCopyApi = vi.hoisted(() => ({ copySharedList: vi.fn(), duplicateList: vi.fn(), resolveReferences: vi.fn() }));
vi.mock("../api/client", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api/client")>();
  return {
    ...actual,
    request: (path: string, init?: RequestInit) => {
      const match = /^\/shared\/lists\/([^/]+)\/([^/]+)\/copy$/.exec(path);
      if (match && init?.method === "POST") return sharedCopyApi.copySharedList(match[1], match[2]);
      const duplicate = /^\/lists\/([^/]+)\/duplicate$/.exec(path);
      if (duplicate && init?.method === "POST") return sharedCopyApi.duplicateList(decodeURIComponent(duplicate[1]!));
      if (path === "/lists/resolve" && init?.method === "POST") {
        return sharedCopyApi.resolveReferences((JSON.parse(init.body as string) as { lines: string[] }).lines);
      }
      return actual.request(path, init);
    },
  };
});

describe("ListsPage copying a shared list", () => {
  const SHARED_ID = "22222222-2222-4222-8222-222222222222";
  const KEY = "k".repeat(43);
  const COPY: CatalogList = { id: "l-copy", name: "Films to watch together", kind: "custom", itemCount: 1 };

  beforeEach(() => {
    window.sessionStorage.clear();
    sharedCopyApi.copySharedList.mockReset();
  });

  it("copies once, drops the request from the address, and opens the copy", async () => {
    sharedCopyApi.copySharedList.mockResolvedValue({ list: COPY });
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, COPY] });
    window.sessionStorage.setItem("fetch:pending-shared-copy", `${SHARED_ID}/${KEY}`);
    renderPage(`/lists?copyShared=${SHARED_ID}/${KEY}`);

    expect(await screen.findByText("Copied “Films to watch together” to your lists")).toBeInTheDocument();
    await waitFor(() => expect(currentSearch()).toBe("?list=l-copy"));
    expect(sharedCopyApi.copySharedList).toHaveBeenCalledTimes(1);
    expect(sharedCopyApi.copySharedList).toHaveBeenCalledWith(SHARED_ID, KEY);
    expect(window.sessionStorage.getItem("fetch:pending-shared-copy")).toBeNull();
  });

  it("takes the request off the address before the answer comes, so a reload can't copy twice", async () => {
    let finish: (value: { list: CatalogList }) => void = () => {};
    sharedCopyApi.copySharedList.mockImplementation(() => new Promise((resolve) => { finish = resolve; }));
    renderPage(`/lists?copyShared=${SHARED_ID}/${KEY}`);

    await waitFor(() => expect(currentSearch()).toBe(""));
    expect(sharedCopyApi.copySharedList).toHaveBeenCalledTimes(1);
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, COPY] });
    act(() => finish({ list: COPY }));
    await waitFor(() => expect(currentSearch()).toBe("?list=l-copy"));
  });

  it("says nothing when the profile changed while the copy was out", async () => {
    const { runtimeConfig } = await import("../api/runtime");
    let finish: (value: { list: CatalogList }) => void = () => {};
    sharedCopyApi.copySharedList.mockImplementation(() => new Promise((resolve) => { finish = resolve; }));
    renderPage(`/lists?copyShared=${SHARED_ID}/${KEY}`);
    await waitFor(() => expect(sharedCopyApi.copySharedList).toHaveBeenCalledTimes(1));

    const before = runtimeConfig.getProfileId();
    runtimeConfig.setProfileId("p-someone-else");
    try {
      await act(async () => finish({ list: COPY }));
      expect(screen.queryByText(/Copied “Films to watch together”/)).not.toBeInTheDocument();
      expect(currentSearch()).toBe("");
    } finally {
      if (before) runtimeConfig.setProfileId(before);
      else runtimeConfig.clearProfileId();
    }
  });

  it("says so when the list isn't shared any more", async () => {
    sharedCopyApi.copySharedList.mockRejectedValue(new ApiError("gone", 404));
    renderPage(`/lists?copyShared=${SHARED_ID}/${KEY}`);

    expect(await screen.findByText("This list isn't shared any more")).toBeInTheDocument();
    await waitFor(() => expect(currentSearch()).toBe(""));
  });

  it("ignores a malformed request", async () => {
    renderPage("/lists?copyShared=nonsense");

    await waitFor(() => expect(currentSearch()).toBe(""));
    expect(sharedCopyApi.copySharedList).not.toHaveBeenCalled();
  });
});

describe("ListsPage duplicating a list (#1263)", () => {
  const COPY: CatalogList = { id: "l-dup", name: "Copy of Sci-Fi Night", kind: "custom", itemCount: 1 };

  beforeEach(() => {
    sharedCopyApi.duplicateList.mockReset();
  });

  it("duplicates from the overflow menu, then opens the copy and says so", async () => {
    const user = userEvent.setup();
    sharedCopyApi.duplicateList.mockResolvedValue({ list: COPY });
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    const listCalls = getLists.mock.calls.length;
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, COPY] });

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Duplicate" }));

    expect(await screen.findByText("Duplicated as “Copy of Sci-Fi Night”")).toBeInTheDocument();
    expect(sharedCopyApi.duplicateList).toHaveBeenCalledWith(SCIFI.id);
    await waitFor(() => expect(currentSearch()).toBe("?list=l-dup"));
    expect(await screen.findByRole("heading", { name: "Copy of Sci-Fi Night" })).toBeInTheDocument();
    expect(getLists.mock.calls.length).toBeGreaterThan(listCalls);
  });

  it("offers Duplicate on the watchlist, but not Delete", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "More list actions" }));

    expect(screen.getByRole("button", { name: "Duplicate" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /delete list/i })).not.toBeInTheDocument();
  });

  it("says so, and stays on the list, when the copy fails", async () => {
    const user = userEvent.setup();
    sharedCopyApi.duplicateList.mockRejectedValue(new Error("server down"));
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Duplicate" }));

    expect(await screen.findByText("Couldn't duplicate the list (server down)")).toBeInTheDocument();
    expect(currentSearch()).toBe(`?list=${SCIFI.id}`);
  });
});

describe("ListsPage merging a list into another (#1265)", () => {
  const HORROR: CatalogList = { id: "l-horror", name: "Horror", kind: "custom", itemCount: 2 };
  const addToListBulk = vi.mocked(api.addToListBulk);
  const reorderList = vi.mocked(api.reorderList);
  let horrorItems: ListItemWithMeta[] = [];
  let scifiItems: ListItemWithMeta[] = [];

  beforeEach(() => {
    window.localStorage.clear();
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        observe() {}
        unobserve() {}
        disconnect() {}
      }
    );
    addToListBulk.mockReset();
    // What the server does: the added titles join the target, unplaced, newest.
    addToListBulk.mockImplementation(async (listId, items) => {
      if (listId === HORROR.id) {
        horrorItems = [
          ...horrorItems,
          ...items.map((item) => ({ ...itemIn(HORROR, item.title ?? item.imdbId), addedAt: "2026-02-01T00:00:00.000Z" })),
        ];
      }
      return { added: items };
    });
    reorderList.mockReset();
    reorderList.mockResolvedValue(undefined as never);
    vi.mocked(api.removeFromListBulk).mockReset();
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, HORROR] });
    // Newest first in My order: Solaris, Stalker, Mirror.
    scifiItems = [
      { ...itemIn(SCIFI, "Solaris"), addedAt: "2026-01-03T00:00:00.000Z" },
      { ...itemIn(SCIFI, "Stalker"), addedAt: "2026-01-02T00:00:00.000Z" },
      { ...itemIn(SCIFI, "Mirror"), addedAt: "2026-01-01T00:00:00.000Z" },
    ];
    // Arranged: Stalker, then Alien.
    horrorItems = [
      { ...itemIn(HORROR, "Alien"), position: 1 },
      { ...itemIn(HORROR, "Stalker"), position: 0 },
    ];
    getListItems.mockImplementation(async (listId: string) => ({
      items: listId === HORROR.id ? horrorItems : listId === SCIFI.id ? scifiItems : [itemIn(WATCHLIST, "Alien")],
    }));
  });

  const openMerge = async (user: ReturnType<typeof userEvent.setup>) => {
    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Merge into…" }));
    return within(screen.getByRole("group", { name: "Merge into another list" }));
  };

  it("appends this list's new titles to the target in this list's order, after its arranged order", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    expect(await screen.findByText("Added 2 titles to Horror; 1 was already there")).toBeInTheDocument();
    expect(addToListBulk).toHaveBeenCalledTimes(1);
    expect(addToListBulk).toHaveBeenCalledWith(HORROR.id, [
      { type: "movie", imdbId: "tt-solaris", title: "Solaris" },
      { type: "movie", imdbId: "tt-mirror", title: "Mirror" },
    ]);
    // An append of just the new titles, in Sci-Fi Night's order (#1394):
    // nothing of Horror's own order is restated, so nothing of it is undone.
    expect(reorderList).toHaveBeenCalledTimes(1);
    expect(reorderList.mock.calls[0]![0]).toBe(HORROR.id);
    expect(reorderList.mock.calls[0]![1].map((item) => item.imdbId)).toEqual(["tt-solaris", "tt-mirror"]);
    expect(reorderList.mock.calls[0]![2]).toEqual({ append: true });
    // This list is left as it was.
    expect(api.removeFromListBulk).not.toHaveBeenCalled();
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    expect(screen.queryByRole("group", { name: "Merge into another list" })).not.toBeInTheDocument();
  });

  it("says so when the new titles couldn't be put at the end of the order", async () => {
    reorderList.mockRejectedValueOnce(new ApiError("Server error", 500));
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    expect(
      await screen.findByText("Added 2 titles to Horror; 1 was already there; couldn't put them at the end of its order")
    ).toBeInTheDocument();
  });

  // What the server does with an append: the named titles still unarranged go
  // after the arranged ones in the order given; everything else keeps its
  // place, and the other unarranged titles stay unarranged.
  const serverAppend = async (_listId: string, items: { type: string; imdbId: string }[]) => {
    const key = (item: { type: string; imdbId: string }) => `${item.type}:${item.imdbId}`;
    const current = sortItems(horrorItems, "manual");
    const arranged = current.filter((item) => item.position != null);
    const unarranged = new Map(current.filter((item) => item.position == null).map((item) => [key(item), item]));
    const placed = items.filter((item) => unarranged.has(key(item))).map((item) => unarranged.get(key(item))!);
    const placedKeys = new Set(placed.map(key));
    horrorItems = [
      ...[...arranged, ...placed].map((item, position) => ({ ...item, position })),
      ...current.filter((item) => item.position == null && !placedKeys.has(key(item))),
    ];
  };

  it("leaves a new title another tab placed while the merge ran where that tab put it", async () => {
    addToListBulk.mockImplementation(async (_listId, items) => {
      // Another tab arranges Horror with Solaris first as soon as it's added.
      horrorItems = [
        ...horrorItems,
        ...items.map((item) => ({ ...itemIn(HORROR, item.title ?? item.imdbId), addedAt: "2026-02-01T00:00:00.000Z" })),
      ].map((item) => (item.imdbId === "tt-solaris" ? { ...item, position: -1 } : item));
      return { added: items };
    });
    reorderList.mockImplementation(serverAppend);
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    expect(await screen.findByText("Added 2 titles to Horror; 1 was already there")).toBeInTheDocument();
    expect(sortItems(horrorItems, "manual").map((item) => item.imdbId)).toEqual([
      "tt-solaris",
      "tt-stalker",
      "tt-alien",
      "tt-mirror",
    ]);
  });

  it("places a merge of more than 5,000 titles in this list's order, 5,000 an append", async () => {
    // Oldest first, so the server's newest-first order for them is reversed.
    scifiItems = Array.from({ length: 5003 }, (_, i) => ({
      ...itemIn(SCIFI, `Film${String(i).padStart(4, "0")}`),
      position: i,
      addedAt: new Date(Date.UTC(2025, 0, 1) + i * 60_000).toISOString(),
    }));
    addToListBulk.mockImplementation(async (listId, items) => {
      if (listId === HORROR.id) {
        horrorItems = [
          ...horrorItems,
          ...items.map((item, i) => ({
            ...itemIn(HORROR, item.title ?? item.imdbId),
            addedAt: new Date(Date.UTC(2026, 1, 1) + horrorItems.length * 1000 + i).toISOString(),
          })),
        ];
      }
      return { added: items };
    });
    // Another tab puts Alien first between the two appends: that stands.
    reorderList.mockImplementation(async (listId, items) => {
      await serverAppend(listId, items);
      if (reorderList.mock.calls.length === 1) {
        horrorItems = horrorItems.map((item) =>
          item.imdbId === "tt-alien" ? { ...item, position: -1 } : item
        );
      }
    });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film0000");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    // Not findByText: querying a page of 5,000 titles over and over is slower
    // than the toast stays up.
    await waitFor(() => expect(reorderList).toHaveBeenCalledTimes(2), { timeout: 20_000 });
    expect(reorderList.mock.calls.map(([, items]) => items.length)).toEqual([5000, 3]);
    const order = sortItems(horrorItems, "manual").map((item) => item.imdbId);
    expect(order.slice(0, 2)).toEqual(["tt-alien", "tt-stalker"]);
    expect(order.slice(2)).toEqual(scifiItems.map((item) => item.imdbId));
  }, 30_000);

  it("adds in chunks of 500, in the list's sort, and leaves a never-arranged target's order alone", async () => {
    scifiItems = Array.from({ length: 600 }, (_, i) => itemIn(SCIFI, `Film${String(i).padStart(3, "0")}`));
    horrorItems = [];
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Film000");
    await user.selectOptions(screen.getByLabelText("Sort by"), "name");
    await user.click(screen.getByRole("button", { name: "Reverse order" }));

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    expect(await screen.findByText("Added 600 titles to Horror")).toBeInTheDocument();
    expect(addToListBulk.mock.calls.map(([, items]) => items.length)).toEqual([500, 100]);
    expect(addToListBulk.mock.calls[0]![1][0]).toMatchObject({ imdbId: "tt-film599" });
    expect(addToListBulk.mock.calls[1]![1][99]).toMatchObject({ imdbId: "tt-film000" });
    expect(reorderList).not.toHaveBeenCalled();
  });

  it("asks before merging into a linked list, and adds nothing until Merge", async () => {
    getLists.mockResolvedValue({
      lists: [
        WATCHLIST,
        SCIFI,
        { ...HORROR, link: { provider: "trakt", remoteId: "1", remoteName: "Horror", lastSyncedAt: null, lastError: null } },
      ],
    });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));

    expect(picker.getByText("This also adds the titles to your linked Trakt list.")).toBeInTheDocument();
    expect(getListItems).not.toHaveBeenCalledWith(HORROR.id);
    expect(addToListBulk).not.toHaveBeenCalled();

    await user.click(picker.getByRole("button", { name: "Merge" }));
    expect(await screen.findByText("Added 2 titles to Horror; 1 was already there")).toBeInTheDocument();
  });

  it("merges nothing when the linked list's confirm is cancelled", async () => {
    getLists.mockResolvedValue({
      lists: [
        WATCHLIST,
        SCIFI,
        { ...HORROR, link: { provider: "mdblist", remoteId: "1", remoteName: "Horror", lastSyncedAt: null, lastError: null } },
      ],
    });
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);
    await user.click(picker.getByRole("button", { name: "Horror" }));
    expect(picker.getByText("This also adds the titles to your linked MDBList list.")).toBeInTheDocument();
    await user.click(picker.getByRole("button", { name: "Cancel" }));

    expect(screen.queryByRole("group", { name: "Merge into another list" })).not.toBeInTheDocument();
    expect(addToListBulk).not.toHaveBeenCalled();
  });

  it("merges the watchlist into a list you made", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("Alien");

    const picker = await openMerge(user);
    expect(picker.queryByRole("button", { name: "Watchlist" })).not.toBeInTheDocument();
    await user.click(picker.getByRole("button", { name: "Sci-Fi Night" }));

    expect(await screen.findByText("Added 1 title to Sci-Fi Night")).toBeInTheDocument();
    expect(addToListBulk).toHaveBeenCalledWith(SCIFI.id, [{ type: "movie", imdbId: "tt-alien", title: "Alien" }]);
  });

  it("offers only the other lists you made as targets, not the watchlist", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");

    const picker = await openMerge(user);

    expect(picker.getAllByRole("button").map((button) => button.textContent)).toEqual(["Horror", "Cancel"]);
  });
});

describe("ListsPage exporting a list (#1264)", () => {
  const items = () => ({
    items: [
      { ...itemIn(WATCHLIST, "Alien"), imdbId: "tt0078748", addedAt: "2026-01-01T00:00:00.000Z" },
      {
        ...itemIn(WATCHLIST, "Crouching Tiger, Hidden Dragon"),
        imdbId: "tt0190332",
        type: "series" as const,
        addedAt: "2026-01-02T00:00:00.000Z",
      },
    ],
  });

  beforeEach(() => {
    getListItems.mockImplementation(async () => items());
  });

  it("offers the CSV exports and Copy as text on the watchlist", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "More list actions" }));

    expect(screen.getByRole("button", { name: "Export as IMDb CSV" })).toBeEnabled();
    expect(screen.getByRole("button", { name: "Export as Letterboxd CSV" })).toBeEnabled();
    expect(screen.getByRole("button", { name: "Copy as text" })).toBeEnabled();
  });

  it("downloads the whole list in its sort as an IMDb CSV named after the list", async () => {
    const user = userEvent.setup();
    const blobs: Blob[] = [];
    const createObjectURL = vi.fn((blob: Blob) => {
      blobs.push(blob);
      return "blob:export";
    });
    // jsdom has no object URLs.
    const { createObjectURL: hadCreate, revokeObjectURL: hadRevoke } = URL;
    Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
    let downloaded = "";
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (this: HTMLAnchorElement) {
      downloaded = this.download;
    });
    try {
      renderPage(`/lists?list=${WATCHLIST.id}`);
      await screen.findByText("Alien");
      // A search narrows the grid, not the export.
      await user.type(screen.getByLabelText("Search within list"), "alien");

      await user.click(screen.getByRole("button", { name: "More list actions" }));
      await user.click(screen.getByRole("button", { name: "Export as IMDb CSV" }));

      expect(downloaded).toBe("Watchlist.csv");
      expect(await blobs[0]!.text()).toBe(
        "Position,Const,Title,Title Type,Year\r\n" +
          '1,tt0190332,"Crouching Tiger, Hidden Dragon",tvSeries,2001\r\n' +
          "2,tt0078748,Alien,movie,2001\r\n"
      );
    } finally {
      click.mockRestore();
      Object.assign(URL, { createObjectURL: hadCreate, revokeObjectURL: hadRevoke });
    }
  });

  it("copies the list as text and says so", async () => {
    const user = userEvent.setup();
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, "clipboard", { value: { writeText }, configurable: true });
    try {
      renderPage(`/lists?list=${WATCHLIST.id}`);
      await screen.findByText("Alien");

      await user.click(screen.getByRole("button", { name: "More list actions" }));
      await user.click(screen.getByRole("button", { name: "Copy as text" }));

      expect(await screen.findByText("Copied 2 titles from Watchlist")).toBeInTheDocument();
      expect(writeText).toHaveBeenCalledWith("Crouching Tiger, Hidden Dragon (2001)\nAlien (2001)");
    } finally {
      Reflect.deleteProperty(navigator, "clipboard");
    }
  });

  it("offers no export of an empty list", async () => {
    const user = userEvent.setup();
    getListItems.mockImplementation(async () => ({ items: [] }));
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("This list is empty");

    await user.click(screen.getByRole("button", { name: "More list actions" }));

    expect(screen.getByRole("button", { name: "Export as IMDb CSV" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Copy as text" })).toBeDisabled();
  });
});

describe("ListsPage the watchlist's Trakt mirroring (#1280)", () => {
  it("says the watchlist is kept in step with Trakt, with a link to the Trakt settings", async () => {
    getLists.mockResolvedValue({ lists: [{ ...WATCHLIST, traktMirror: true }, SCIFI] });
    renderPage(`/lists?list=${WATCHLIST.id}`);

    expect(await screen.findByText(/Kept in step with your Trakt watchlist/)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Trakt settings" })).toHaveAttribute("href", "/settings?section=trakt");
  });

  it("says nothing when Trakt isn't connected", async () => {
    getLists.mockResolvedValue({ lists: [{ ...WATCHLIST, traktMirror: false }, SCIFI] });
    renderPage(`/lists?list=${WATCHLIST.id}`);
    await screen.findByText("Alien");

    expect(screen.queryByText(/Kept in step with your Trakt watchlist/)).not.toBeInTheDocument();
  });
});

describe("ListsPage filters inside a list (#1267)", () => {
  const titled = (
    name: string,
    type: "movie" | "series",
    year: number | null,
    genres: string[],
    rating: number | null
  ): ListItemWithMeta => ({
    ...itemIn(SCIFI, name),
    type,
    metadata: { name, poster: null, year, genres, rating },
  });

  beforeEach(() => {
    window.localStorage.clear();
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        observe() {}
        unobserve() {}
        disconnect() {}
      }
    );
    getListItems.mockImplementation(async () => ({
      items: [
        titled("Solaris", "movie", 1972, ["Drama", "Science Fiction"], 7.6),
        titled("Stalker", "movie", 1979, ["Drama"], 8.1),
        titled("Severance", "series", 2022, ["Drama", "Mystery"], 8.4),
        titled("Dark", "series", 2017, ["Mystery", "Science Fiction"], 6.4),
        // No metadata row yet: shown until a filter that reads one is set.
        { ...itemIn(SCIFI, "Pending"), metadata: null },
      ],
    }));
  });

  const shown = () =>
    screen
      .queryAllByRole("button", { name: /^Open details for/ })
      .map((el) => el.getAttribute("aria-label")!.replace("Open details for ", ""))
      .sort();

  const openFilters = async (user: ReturnType<typeof userEvent.setup>) => {
    renderPage(`/lists?list=${SCIFI.id}`);
    await screen.findByText("Solaris");
    await user.click(screen.getByRole("button", { name: "Filters" }));
  };
  const typeFilter = (name: string) =>
    within(screen.getByRole("group", { name: "Filter by type" })).getByRole("button", { name });

  it("narrows by type, genre, years and rating, ANDing them, and clears", async () => {
    const user = userEvent.setup();
    await openFilters(user);
    const loads = getListItems.mock.calls.length;

    await user.click(typeFilter("Shows"));
    expect(shown()).toEqual(["Dark", "Severance"]);
    expect(screen.getByRole("button", { name: "Filters (1 active)" })).toBeInTheDocument();

    await user.click(within(screen.getByRole("group", { name: "Genres" })).getByRole("button", { name: "Science Fiction" }));
    expect(shown()).toEqual(["Dark"]);
    expect(screen.getByRole("button", { name: "Filters (2 active)" })).toBeInTheDocument();

    await user.click(typeFilter("All"));
    expect(shown()).toEqual(["Dark", "Solaris"]);

    await user.type(screen.getByLabelText("Latest year"), "2000");
    expect(shown()).toEqual(["Solaris"]);

    await user.selectOptions(screen.getByLabelText("TMDB rating"), "8");
    expect(shown()).toEqual([]);
    expect(screen.getByText("No titles match")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Filters (3 active)" })).toBeInTheDocument();

    await user.click(screen.getAllByRole("button", { name: "Clear filters" })[0]!);
    expect(shown()).toEqual(["Dark", "Pending", "Severance", "Solaris", "Stalker"]);
    expect(screen.getByRole("button", { name: "Filters" })).toBeInTheDocument();
    // Filtering asks the server nothing.
    expect(getListItems.mock.calls.length).toBe(loads);
  });

  it("narrows by a year range and by a minimum rating", async () => {
    const user = userEvent.setup();
    await openFilters(user);

    await user.type(screen.getByLabelText("Earliest year"), "1975");
    await user.type(screen.getByLabelText("Latest year"), "2020");
    expect(shown()).toEqual(["Dark", "Stalker"]);

    await user.clear(screen.getByLabelText("Earliest year"));
    await user.clear(screen.getByLabelText("Latest year"));
    expect(shown()).toHaveLength(5);
    await user.selectOptions(screen.getByLabelText("TMDB rating"), "8");
    expect(shown()).toEqual(["Severance", "Stalker"]);
  });

  it("selects only the filtered titles with Select all", async () => {
    const user = userEvent.setup();
    await openFilters(user);
    await user.click(typeFilter("Films"));
    expect(shown()).toEqual(["Pending", "Solaris", "Stalker"]);

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("button", { name: "Select all" }));

    expect(screen.getByText("3 selected")).toBeInTheDocument();
  });

  describe("watched (#1269)", () => {
    const getWatchedTitles = vi.mocked(api.getWatchedTitles);
    const watchedFilter = (name: string) =>
      within(screen.getByRole("group", { name: "Filter by watched" })).getByRole("button", { name });

    beforeEach(() => {
      getWatchedTitles.mockReset();
      // A film logged, and a show with an episode logged: both count as watched.
      getWatchedTitles.mockResolvedValue({ movies: ["tt-stalker"], series: ["tt-dark"] });
    });

    it("hides watched films and shows with Unwatched, shows only them with Watched", async () => {
      const user = userEvent.setup();
      await openFilters(user);

      await user.click(watchedFilter("Unwatched"));
      await waitFor(() => expect(shown()).toEqual(["Pending", "Severance", "Solaris"]));
      expect(screen.getByRole("button", { name: "Filters (1 active)" })).toBeInTheDocument();

      await user.click(watchedFilter("Watched"));
      expect(shown()).toEqual(["Dark", "Stalker"]);

      await user.click(watchedFilter("All"));
      expect(shown()).toHaveLength(5);
      expect(getWatchedTitles).toHaveBeenCalledTimes(1);
    });

    it("asks nothing until the watched filter is used", async () => {
      const user = userEvent.setup();
      await openFilters(user);
      await user.click(watchedFilter("All"));
      await user.click(typeFilter("Shows"));

      expect(getWatchedTitles).not.toHaveBeenCalled();
    });

    it("uses a recent answer at once, without asking again", async () => {
      writeCache(looseCacheKey(cacheKeys.watchedTitles), ["tt-solaris"]);
      const user = userEvent.setup();
      await openFilters(user);

      await user.click(watchedFilter("Watched"));
      expect(shown()).toEqual(["Solaris"]);
      expect(getWatchedTitles).not.toHaveBeenCalled();
    });

    it("keeps the grid while loading, then says so and goes back to All when it fails", async () => {
      let fail!: (reason: unknown) => void;
      getWatchedTitles.mockReturnValue(new Promise((_resolve, reject) => (fail = reject)));
      const user = userEvent.setup();
      await openFilters(user);

      await user.click(watchedFilter("Unwatched"));
      expect(screen.getByRole("status", { name: "Loading what you've watched" })).toBeInTheDocument();
      expect(shown()).toHaveLength(5);

      await act(async () => fail(new Error("offline")));
      expect(await screen.findByText(/couldn't load what you've watched/i)).toBeInTheDocument();
      expect(watchedFilter("All")).toHaveAttribute("aria-pressed", "true");
      expect(screen.queryByRole("status", { name: "Loading what you've watched" })).not.toBeInTheDocument();
    });
  });
});

describe("ListsPage smart lists (#1277)", () => {
  // Science Fiction is a film genre only; Drama is both.
  const RULES = { mediaType: "MOVIE" as const, sortBy: "popularity.desc", filters: { withGenres: "878,18" } };
  const SMART: CatalogList = {
    id: "l-smart",
    name: "Popular sci-fi",
    kind: "smart",
    itemCount: 2,
    rules: RULES,
    rulesResolvedAt: "2026-12-08T00:00:00.000Z",
  };
  const SMART_ITEMS = [
    { ...itemIn(SMART, "Dune"), position: 0 },
    { ...itemIn(SMART, "Arrival"), position: 1 },
  ];

  beforeEach(() => {
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, SMART] });
    getListItems.mockImplementation(async (listId: string) => ({
      items: listId === SMART.id ? SMART_ITEMS : [itemIn(SCIFI, "Solaris")],
    }));
    vi.mocked(api.previewCollectionSource).mockResolvedValue({ metas: [] } as never);
    vi.mocked(api.getRegionWatchProviders).mockResolvedValue({ providers: [] } as never);
  });

  it("creates a smart list with its rules", async () => {
    const user = userEvent.setup();
    const created: CatalogList = { ...SMART, id: "l-made", name: "Popular now", itemCount: 0, rules: { mediaType: "TV", sortBy: "popularity.desc" } };
    vi.mocked(api.createList).mockResolvedValue({ list: created });
    renderPage();

    await user.click(await screen.findByRole("button", { name: "New list" }));
    const dialog = within(screen.getByRole("dialog", { name: "New list" }));
    await user.click(dialog.getByRole("button", { name: "Smart list" }));
    await user.click(dialog.getByRole("button", { name: "Shows" }));
    await user.type(dialog.getByLabelText("Name"), "Popular now");
    await user.click(dialog.getByRole("button", { name: "Create" }));

    await waitFor(() =>
      expect(api.createList).toHaveBeenCalledWith(
        "Popular now",
        undefined,
        expect.objectContaining({ mediaType: "TV", sortBy: "popularity.desc" })
      )
    );
    await waitFor(() => expect(currentSearch()).toBe("?list=l-made"));
  });

  it("makes an ordinary list when the kind is left as List", async () => {
    const user = userEvent.setup();
    vi.mocked(api.createList).mockResolvedValue({ list: { id: "l-plain", name: "Plain", kind: "custom", itemCount: 0 } });
    renderPage();

    await user.click(await screen.findByRole("button", { name: "New list" }));
    const dialog = within(screen.getByRole("dialog", { name: "New list" }));
    await user.type(dialog.getByLabelText("Name"), "Plain");
    await user.click(dialog.getByRole("button", { name: "Create" }));

    expect(vi.mocked(api.createList).mock.calls.at(-1)?.[2]).toBeUndefined();
  });

  it("shows a smart list without Add, Select or Reorder, and says where its titles come from", async () => {
    const user = userEvent.setup();
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    expect(screen.getByText(/Fills itself from TMDB · refreshed daily/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Add" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Select" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Reorder" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    expect(screen.getByRole("button", { name: "Edit rules" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Freeze as a list" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /delete list/i })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Duplicate" })).not.toBeInTheDocument();
  });

  it("badges a smart list on the index", async () => {
    renderPage();
    await screen.findByText("Popular sci-fi");
    expect(screen.getByText("Smart")).toBeInTheDocument();
  });

  it("freezes a smart list into an ordinary one with the same titles in the same order", async () => {
    const user = userEvent.setup();
    const frozen: CatalogList = { id: "l-frozen", name: "Popular sci-fi (frozen)", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: frozen });
    vi.mocked(api.addToListBulk).mockResolvedValue({ added: [] });
    vi.mocked(api.reorderList).mockResolvedValue(undefined);
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Freeze as a list" }));

    expect(await screen.findByText("Frozen as “Popular sci-fi (frozen)”")).toBeInTheDocument();
    expect(api.createList).toHaveBeenCalledWith("Popular sci-fi (frozen)", undefined);
    const refs = SMART_ITEMS.map(({ type, imdbId }) => ({ type, imdbId }));
    expect(api.addToListBulk).toHaveBeenCalledWith(
      "l-frozen",
      SMART_ITEMS.map(({ type, imdbId, title }) => ({ type, imdbId, title }))
    );
    expect(vi.mocked(api.reorderList).mock.calls.at(-1)?.[0]).toBe("l-frozen");
    expect(vi.mocked(api.reorderList).mock.calls.at(-1)?.[1].map(({ type, imdbId }) => ({ type, imdbId }))).toEqual(refs);
    await waitFor(() => expect(currentSearch()).toBe("?list=l-frozen"));
  });

  it("saves edited rules, without a film-only genre once it is shows, and reloads the titles", async () => {
    const user = userEvent.setup();
    vi.mocked(api.updateList).mockResolvedValue({ list: SMART } as never);
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "Edit list details and rules" }));
    const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
    await user.click(dialog.getByRole("button", { name: "Shows" }));
    const itemCalls = getListItems.mock.calls.length;
    await user.click(dialog.getByRole("button", { name: "Save" }));

    await waitFor(() =>
      expect(api.updateList).toHaveBeenCalledWith(
        SMART.id,
        expect.objectContaining({ rules: expect.objectContaining({ mediaType: "TV", filters: { withGenres: "18" } }) })
      )
    );
    await waitFor(() => expect(getListItems.mock.calls.length).toBeGreaterThan(itemCalls));
  });

  it("doesn't send the rules again when only the name changed", async () => {
    const user = userEvent.setup();
    // As the server keeps them: no sort and no filters key when none are set.
    const bare: CatalogList = { ...SMART, rules: { mediaType: "MOVIE" } };
    getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI, bare] });
    vi.mocked(api.updateList).mockResolvedValue({ list: bare } as never);
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "Edit list details and rules" }));
    const dialog = within(screen.getByRole("dialog", { name: "Edit list" }));
    await user.clear(dialog.getByLabelText("Name"));
    await user.type(dialog.getByLabelText("Name"), "Renamed");
    await user.click(dialog.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(api.updateList).toHaveBeenCalled());
    const changes = vi.mocked(api.updateList).mock.calls.at(-1)?.[1];
    expect(changes?.name).toBe("Renamed");
    expect(changes).not.toHaveProperty("rules");
  });

  it("deletes a half-made frozen copy when filling it fails, and stays on the list", async () => {
    const user = userEvent.setup();
    const frozen: CatalogList = { id: "l-frozen", name: "Popular sci-fi (frozen)", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: frozen });
    vi.mocked(api.addToListBulk).mockRejectedValue(new Error("server down"));
    vi.mocked(api.deleteList).mockResolvedValue(undefined);
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Freeze as a list" }));

    expect(await screen.findByText("Couldn't freeze the list (server down)")).toBeInTheDocument();
    expect(api.deleteList).toHaveBeenCalledWith("l-frozen");
    expect(currentSearch()).toBe(`?list=${SMART.id}`);
  });

  it("names the partial copy when it can't be deleted either", async () => {
    const user = userEvent.setup();
    const frozen: CatalogList = { id: "l-frozen", name: "Popular sci-fi (frozen)", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: frozen });
    vi.mocked(api.addToListBulk).mockResolvedValue({ added: [] });
    vi.mocked(api.reorderList).mockRejectedValue(new Error("server down"));
    vi.mocked(api.deleteList).mockRejectedValue(new Error("still down"));
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Freeze as a list" }));

    expect(
      await screen.findByText("Couldn't freeze the list (server down). A partial copy, “Popular sci-fi (frozen)”, is in your lists.")
    ).toBeInTheDocument();
  });

  it("doesn't open the frozen copy once the user has gone back to the index", async () => {
    const user = userEvent.setup();
    const frozen: CatalogList = { id: "l-frozen", name: "Popular sci-fi (frozen)", kind: "custom", itemCount: 0 };
    vi.mocked(api.createList).mockResolvedValue({ list: frozen });
    let finishAdd: (value: { added: [] }) => void = () => {};
    vi.mocked(api.addToListBulk).mockImplementation(() => new Promise((resolve) => { finishAdd = resolve; }));
    vi.mocked(api.reorderList).mockResolvedValue(undefined);
    renderPage(`/lists?list=${SMART.id}`);
    await screen.findByText("Dune");

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: "Freeze as a list" }));
    await waitFor(() => expect(api.addToListBulk).toHaveBeenCalled());
    await user.click(screen.getByRole("button", { name: "All lists" }));
    await waitFor(() => expect(currentSearch()).toBe(""));
    await act(async () => finishAdd({ added: [] }));

    expect(await screen.findByText("Frozen as “Popular sci-fi (frozen)”")).toBeInTheDocument();
    expect(currentSearch()).toBe("");
  });
});

// #1016: lists other profiles in the account share with this one.
describe("ListsPage with shared lists", () => {
  const SHARED_VIEW: CatalogList = {
    id: "l-shared-view",
    name: "Sam's favourites",
    kind: "custom",
    itemCount: 1,
    role: "view",
    owner: { profileId: "p-sam", name: "Sam" },
  };
  const SHARED_EDIT: CatalogList = { ...SHARED_VIEW, id: "l-shared-edit", name: "Movie night", role: "edit" };

  beforeEach(() => {
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [SHARED_VIEW, SHARED_EDIT] });
    getListItems.mockImplementation(async (listId: string) => ({
      items: listId === WATCHLIST.id ? [itemIn(WATCHLIST, "Alien")] : [itemIn(SCIFI, "Solaris")],
    }));
  });

  it("puts them under Shared with you on the index, with whose each is", async () => {
    renderPage();

    const group = await screen.findByRole("region", { name: "Shared with you" });
    expect(within(group).getByText("Sam's favourites")).toBeInTheDocument();
    expect(within(group).getByText("Sam · Can view")).toBeInTheDocument();
    expect(within(group).getByText("Sam · Can edit")).toBeInTheDocument();
    expect(vi.mocked(listMembersApi.getSharedLists)).toHaveBeenCalledWith(expect.any(AbortSignal), { covers: true });
  });

  it("opens a view-only list without its edit controls, and can leave it", async () => {
    const user = userEvent.setup();
    vi.mocked(listMembersApi.leaveList).mockResolvedValue(undefined);
    renderPage(`/lists?list=${SHARED_VIEW.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    expect(screen.getByText(/Shared by Sam · Can view/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Add" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Edit list details" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Reorder" })).not.toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Share with profiles" })).not.toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Share this list" })).not.toBeInTheDocument();
    expect(vi.mocked(listMembersApi.getListMembers)).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    expect(screen.queryByRole("button", { name: /delete list/i })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /leave list/i }));

    expect(vi.mocked(listMembersApi.leaveList)).toHaveBeenCalledWith(SHARED_VIEW.id);
    await waitFor(() => expect(currentSearch()).toBe(""));
  });

  it("lets an editor add and arrange, but not rename or delete", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({ items: [itemIn(SHARED_EDIT, "Solaris"), itemIn(SHARED_EDIT, "Stalker")] });
    renderPage(`/lists?list=${SHARED_EDIT.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    expect(screen.getByRole("button", { name: "Add" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Reorder" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Edit list details" })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "More list actions" }));
    expect(screen.queryByRole("button", { name: /delete list/i })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /leave list/i })).toBeInTheDocument();
  });

  it("keeps a collaborator's sort to this view rather than saving it on the list", async () => {
    getListItems.mockResolvedValue({ items: [itemIn(SHARED_EDIT, "Solaris"), itemIn(SHARED_EDIT, "Stalker")] });
    renderPage(`/lists?list=${SHARED_EDIT.id}`);
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Sort by"), { target: { value: "name" } });

    expect(vi.mocked(api.updateList)).not.toHaveBeenCalled();
  });

  it("offers the owner's custom list to the account's other profiles", async () => {
    const user = userEvent.setup();
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [] });
    vi.mocked(listMembersApi.getListMembers).mockResolvedValue({
      members: [{ profileId: "p-sam", name: "Sam", role: "view", createdAt: "2026-12-01T00:00:00.000Z" }],
      available: [{ profileId: "p-kim", name: "Kim" }],
    });
    vi.mocked(listMembersApi.setListMember).mockResolvedValue({
      member: { profileId: "p-kim", name: "Kim", role: "edit", createdAt: "2026-12-02T00:00:00.000Z" },
    });
    renderPage(`/lists?list=${SCIFI.id}`);

    const panel = await screen.findByRole("region", { name: "Share with profiles" });
    expect(within(panel).getByLabelText("Sharing with Sam")).toHaveValue("view");
    expect(within(panel).getByLabelText("Sharing with Kim")).toHaveValue("none");

    await user.selectOptions(within(panel).getByLabelText("Sharing with Kim"), "edit");

    expect(vi.mocked(listMembersApi.setListMember)).toHaveBeenCalledWith(SCIFI.id, "p-kim", "edit");
    await waitFor(() => expect(within(panel).getByLabelText("Sharing with Kim")).toHaveValue("edit"));
  });

  it("makes each shared card a link to the list", async () => {
    const user = userEvent.setup();
    renderPage();

    const group = await screen.findByRole("region", { name: "Shared with you" });
    const card = within(group).getByRole("link", { name: /Sam's favourites/ });
    expect(card).toHaveAttribute("href", `/lists?list=${SHARED_VIEW.id}`);

    await user.click(card);
    expect(await screen.findByText(/Shared by Sam · Can view/)).toBeInTheDocument();
    expect(currentSearch()).toBe(`?list=${SHARED_VIEW.id}`);
  });

  it("drops a list left while the user went on to another, without leaving that one", async () => {
    const user = userEvent.setup();
    let finishLeave!: () => void;
    vi.mocked(listMembersApi.leaveList).mockReturnValue(
      new Promise<void>((resolve) => {
        finishLeave = resolve;
      })
    );
    renderPage(`/lists?list=${SHARED_VIEW.id}`);
    expect(await screen.findByText(/Shared by Sam · Can view/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "More list actions" }));
    await user.click(screen.getByRole("button", { name: /leave list/i }));
    expect(vi.mocked(listMembersApi.leaveList)).toHaveBeenCalledWith(SHARED_VIEW.id);

    // On to the other shared list while the Leave is out.
    await user.click(screen.getByRole("button", { name: "All lists" }));
    await user.click(within(await screen.findByRole("region", { name: "Shared with you" })).getByRole("link", { name: /Movie night/ }));
    expect(await screen.findByText(/Shared by Sam · Can edit/)).toBeInTheDocument();

    // The server no longer shares it with this profile.
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [SHARED_EDIT] });
    await act(async () => finishLeave());

    expect(currentSearch()).toBe(`?list=${SHARED_EDIT.id}`);
    expect(screen.getByText(/Shared by Sam · Can edit/)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "history back" }));
    const group = await screen.findByRole("region", { name: "Shared with you" });
    expect(within(group).queryByText("Sam's favourites")).not.toBeInTheDocument();
  });

  it("says the shared lists didn't load, rather than that the list is gone, and retries", async () => {
    const user = userEvent.setup();
    vi.mocked(listMembersApi.getSharedLists).mockRejectedValueOnce(new Error("Network down"));
    renderPage(`/lists?list=${SHARED_VIEW.id}`);

    expect(await screen.findByText("Couldn't load the lists shared with you")).toBeInTheDocument();
    expect(screen.queryByText(/no longer exists/i)).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText(/Shared by Sam · Can view/)).toBeInTheDocument();
  });

  it("doesn't call a shared link missing while its retry is still out, after an empty cached answer", async () => {
    const user = userEvent.setup();
    writeCache(looseCacheKey(cacheKeys.listsShared), []);
    let answer: (value: { lists: CatalogList[] }) => void = () => {};
    vi.mocked(listMembersApi.getSharedLists)
      .mockRejectedValueOnce(new Error("Network down"))
      .mockImplementationOnce(() => new Promise((resolve) => (answer = resolve)));
    renderPage(`/lists?list=${SHARED_VIEW.id}`);

    expect(await screen.findByText("Couldn't load the lists shared with you")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));
    expect(screen.queryByText(/no longer exists/i)).not.toBeInTheDocument();

    await act(async () => answer({ lists: [SHARED_VIEW] }));
    expect(await screen.findByText(/Shared by Sam · Can view/)).toBeInTheDocument();
  });

  it("still calls a shared link missing once the shared lists answered without it", async () => {
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [] });
    renderPage(`/lists?list=${SHARED_VIEW.id}`);

    expect(await screen.findByText(/no longer exists/i)).toBeInTheDocument();
  });

  it("says when it couldn't load who the owner's list is shared with, and retries", async () => {
    const user = userEvent.setup();
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [] });
    vi.mocked(listMembersApi.getListMembers)
      .mockRejectedValueOnce(new Error("Network down"))
      .mockResolvedValueOnce({ members: [], available: [{ profileId: "p-kim", name: "Kim" }] });
    renderPage(`/lists?list=${SCIFI.id}`);

    expect(await screen.findByText("Couldn't load who this list is shared with.")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    const panel = await screen.findByRole("region", { name: "Share with profiles" });
    expect(within(panel).getByLabelText("Sharing with Kim")).toHaveValue("none");
    expect(vi.mocked(listMembersApi.getListMembers)).toHaveBeenCalledTimes(2);
  });
});
