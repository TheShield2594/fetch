import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { TitlePanelProvider } from "../components/media-detail/titlePanel";
import { ApiError, type CatalogList, type ListItemWithMeta, OfflineWriteQueuedError, type PlaybackProgress, type SeriesProgress } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { ShelfPage } from "./ShelfPage";
import { first } from "../test/present";
import { cachePrefixes } from "../utils/cacheKeys";
import { currentRefresh } from "../hooks/usePullToRefresh";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getLists: vi.fn(),
      getListItems: vi.fn(),
      getAllListItems: vi.fn(),
      getSeriesProgress: vi.fn(),
      getCheckin: vi.fn(),
      getWatchHistory: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
      getPlayback: vi.fn(),
      deletePlayback: vi.fn(),
      savePlayback: vi.fn(),
      logWatch: vi.fn(),
      getEveryRating: vi.fn(),
      getTrending: vi.fn(),
      addToList: vi.fn(),
      removeFromList: vi.fn(),
      addToListBulk: vi.fn(),
      removeFromListBulk: vi.fn(),
      getWatchedTitles: vi.fn(),
      getCalendar: vi.fn(),
      getTags: vi.fn(),
      getTagItems: vi.fn(),
    },
  };
});

// The panel has its own suites' worth of behaviour; this file is about the
// page that opens it.
vi.mock("../components/MediaDetailPanel", async () => ({
  useDetailPanel: (await import("../components/media-detail/useDetailPanel")).useDetailPanel,
  DetailPanel: ({
    item,
    onClose,
  }: {
    item: { name: string; year: number | null; genres: string[] };
    onClose: () => void;
  }) => (
    <div>
      <p>Detail panel: {item.name}</p>
      <p>Panel facts: {[item.year, ...item.genres].filter(Boolean).join(" · ") || "none"}</p>
      <button type="button" onClick={onClose}>close panel</button>
    </div>
  ),
}));

// The client's count of writes sent, which tells the page whether a closing
// panel changed anything. The API itself is mocked, so it is moved by hand.
const writes = vi.hoisted(() => ({ count: 0 }));
vi.mock("../api/client", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/client")>()),
  getWriteCount: () => writes.count,
}));

const { api } = await import("../api");
const getLists = vi.mocked(api.getLists);
const getListItems = vi.mocked(api.getListItems);
const getAllListItems = vi.mocked(api.getAllListItems);
const getSeriesProgress = vi.mocked(api.getSeriesProgress);
const getCheckin = vi.mocked(api.getCheckin);
const getWatchHistory = vi.mocked(api.getWatchHistory);
const markNextEpisodeWatched = vi.mocked(api.markNextEpisodeWatched);
const getPlayback = vi.mocked(api.getPlayback);
const deletePlayback = vi.mocked(api.deletePlayback);
const savePlayback = vi.mocked(api.savePlayback);
const logWatch = vi.mocked(api.logWatch);
const getEveryRating = vi.mocked(api.getEveryRating);
const getTrending = vi.mocked(api.getTrending);
const addToList = vi.mocked(api.addToList);
const addToListBulk = vi.mocked(api.addToListBulk);
const removeFromListBulk = vi.mocked(api.removeFromListBulk);
const removeFromList = vi.mocked(api.removeFromList);
const getWatchedTitles = vi.mocked(api.getWatchedTitles);
const getCalendar = vi.mocked(api.getCalendar);
const getTags = vi.mocked(api.getTags);
const getTagItems = vi.mocked(api.getTagItems);

const paused = (over: Partial<PlaybackProgress> = {}): PlaybackProgress => ({
  id: "p1",
  type: "movie",
  imdbId: "tt1",
  season: null,
  episode: null,
  progress: 40,
  positionSeconds: 2_880,
  durationSeconds: 7_200,
  // Recent, by the clock the test runs on: Up next keeps only what was touched in the last two
  // months, so a fixed date here stopped being "Up next" two months after it was written.
  pausedAt: new Date(Date.now() - 2 * 24 * 60 * 60 * 1000).toISOString(),
  name: "Understudy",
  poster: null,
  ...over,
});

const list = (id: string, name: string): CatalogList => ({ id, name, kind: "custom", itemCount: 1 });

const item = (imdbId: string, name: string, over: Partial<ListItemWithMeta> = {}): ListItemWithMeta => ({
  listId: "l1",
  type: "movie",
  imdbId,
  addedAt: "2026-03-01T00:00:00.000Z",
  metadata: { name, poster: null, year: 2019, genres: [], rating: null },
  ...over,
});

const series = (over: Partial<SeriesProgress> = {}): SeriesProgress => ({
  imdbId: "tt9",
  name: "The Long Shore",
  lastSeason: 3,
  lastEpisode: 3,
  nextSeason: 3,
  nextEpisode: 4,
  seasonWatchedEpisodes: 3,
  seasonTotalEpisodes: 8,
  ...over,
});

function renderShelf(path = "/") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <ToastProvider>
        <TitlePanelProvider pageTitle="Shelf" appName="Fetch">
          <ShelfPage />
        </TitlePanelProvider>
      </ToastProvider>
    </MemoryRouter>
  );
}

beforeEach(() => {
  getLists.mockResolvedValue({ lists: [list("l1", "Watchlist")] });
  getListItems.mockResolvedValue({ items: [] });
  // The library route answers what the per-list route would for every list,
  // so each test can describe its lists the way it always has.
  getAllListItems.mockImplementation(async () => {
    const { lists } = await getLists();
    const pages = await Promise.all(lists.map((l) => getListItems(l.id)));
    return { items: pages.flatMap((page) => page.items) };
  });
  getSeriesProgress.mockResolvedValue([]);
  getCheckin.mockResolvedValue({ checkin: null });
  getWatchHistory.mockResolvedValue([]);
  getPlayback.mockResolvedValue({ playback: [] });
  deletePlayback.mockResolvedValue(undefined);
  logWatch.mockResolvedValue({ watchEvent: { id: "we-1" } });
  getEveryRating.mockResolvedValue({ ratings: [] });
  // No artwork by default: the plain empty state, as without a TMDB key.
  getTrending.mockResolvedValue({ metas: [] });
  addToList.mockResolvedValue(undefined);
  addToListBulk.mockResolvedValue({ added: [] });
  removeFromListBulk.mockResolvedValue({ removed: [] });
  removeFromList.mockResolvedValue(undefined);
  getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
  getCalendar.mockResolvedValue({ calendar: [] });
});

describe("ShelfPage", () => {
  // #976: every mount used to refetch everything, so touring the app spent the
  // API's rate limit on answers already on screen.
  it("does not ask again on a return visit while what it has is fresh", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    const first = renderShelf();
    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    first.unmount();
    const callsAfterFirstVisit = getLists.mock.calls.length;
    const progressCalls = getSeriesProgress.mock.calls.length;

    renderShelf();
    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    expect(getLists).toHaveBeenCalledTimes(callsAfterFirstVisit);
    expect(getSeriesProgress).toHaveBeenCalledTimes(progressCalls);
  });

  it("asks again once a write has dropped part of what it holds", async () => {
    const { invalidate } = await import("../utils/dataCache");
    const first = renderShelf();
    await waitFor(() => expect(getSeriesProgress).toHaveBeenCalled());
    await screen.findByText("Nothing on the shelf yet");
    first.unmount();
    const progressCalls = getSeriesProgress.mock.calls.length;

    // What logging a watch does (`invalidatedCachePrefixes`).
    invalidate(cachePrefixes.dash);
    renderShelf();
    await waitFor(() => expect(getSeriesProgress).toHaveBeenCalledTimes(progressCalls + 1));
  });

  // #1104: an app left open showed what was true when it was opened.
  it("asks again when shown again, only once what it holds is no longer fresh", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf();
    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    const progressCalls = getSeriesProgress.mock.calls.length;

    document.dispatchEvent(new Event("visibilitychange"));
    expect(getSeriesProgress).toHaveBeenCalledTimes(progressCalls);

    const now = Date.now();
    const clock = vi.spyOn(Date, "now").mockReturnValue(now + 60_000);
    try {
      document.dispatchEvent(new Event("visibilitychange"));
      await waitFor(() => expect(getSeriesProgress).toHaveBeenCalledTimes(progressCalls + 1));
    } finally {
      clock.mockRestore();
    }
  });

  // An episode finished on the TV shows here without touching the page.
  it("follows a watch made elsewhere while left open, and at once when told watch state changed", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    getPlayback.mockResolvedValueOnce({ playback: [paused()] });
    renderShelf();
    const section = await screen.findByRole("region", { name: "Up next" });
    expect(within(section).getByText("72 min left")).toBeInTheDocument();
    const playbackCalls = getPlayback.mock.calls.length;

    // The TV finished it: the website no longer has the resume point.
    getPlayback.mockResolvedValue({ playback: [] });
    const { WATCH_STATE_STALE_EVENT } = await import("../api");
    window.dispatchEvent(new Event(WATCH_STATE_STALE_EVENT));
    await waitFor(() => expect(getPlayback).toHaveBeenCalledTimes(playbackCalls + 1));
    await waitFor(() => expect(screen.queryByText("72 min left")).not.toBeInTheDocument());
  });

  it("asks again on a return visit when one of its questions failed", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    getPlayback.mockRejectedValueOnce(new Error("down"));
    const first = renderShelf();
    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    await waitFor(() => expect(getPlayback).toHaveBeenCalledTimes(1));
    first.unmount();

    // The stand-in `[]` for the failed playback is not an answer to keep.
    getPlayback.mockResolvedValue({ playback: [paused()] });
    renderShelf();
    await waitFor(() => expect(getPlayback).toHaveBeenCalledTimes(2));
    const section = await screen.findByRole("region", { name: "Up next" });
    expect(within(section).getByText("72 min left")).toBeInTheDocument();
  });

  it("puts shows and films in one grid rather than separate destinations", async () => {
    getListItems.mockResolvedValue({
      items: [item("tt1", "Understudy"), item("tt2", "Cold Harbour", { type: "series" })],
    });
    renderShelf();

    for (const title of ["Understudy", "Cold Harbour"]) {
      expect(await screen.findByText(title)).toBeInTheDocument();
    }
  });

  it("collects the union of every list, not just the one that happens to be selected", async () => {
    getLists.mockResolvedValue({ lists: [list("l1", "Watchlist"), list("l2", "Rewatch")] });
    getListItems.mockImplementation(async (listId: string) => ({
      items: listId === "l1" ? [item("tt1", "Understudy")] : [item("tt2", "Nightjar")],
    }));
    renderShelf();

    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    expect(screen.getByText("Nightjar")).toBeInTheDocument();
  });

  it("asks for the library in one request however many lists there are", async () => {
    getLists.mockResolvedValue({ lists: ["a", "b", "c", "d", "e"].map((id) => list(id, id)) });
    getAllListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf();

    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    expect(getAllListItems).toHaveBeenCalledTimes(1);
    expect(getListItems).not.toHaveBeenCalled();
  });

  it("asks list by list on an API without the library route, and keeps the grid up when one list fails", async () => {
    getAllListItems.mockRejectedValue(new ApiError("That isn't on the server.", 404));
    getLists.mockResolvedValue({ lists: [list("l1", "Watchlist"), list("l2", "Broken")] });
    getListItems.mockImplementation(async (listId: string) => {
      if (listId === "l2") throw new Error("nope");
      return { items: [item("tt1", "Understudy")] };
    });
    renderShelf();

    expect(await screen.findByText("Understudy")).toBeInTheDocument();
  });

  it("asks for a list again on a return visit when it failed on an API without the library route", async () => {
    getAllListItems.mockRejectedValue(new ApiError("That isn't on the server.", 404));
    getLists.mockResolvedValue({ lists: [list("l1", "Watchlist"), list("l2", "Broken")] });
    getListItems.mockImplementation(async (listId: string) => {
      if (listId === "l2") throw new Error("nope");
      return { items: [item("tt1", "Understudy")] };
    });
    const first = renderShelf();
    expect(await screen.findByText("Understudy")).toBeInTheDocument();
    first.unmount();

    // The library minus the failed list is not an answer to keep: back within
    // the window, the page asks again and the recovered list shows up.
    getListItems.mockImplementation(async (listId: string) => ({
      items: [listId === "l2" ? item("tt2", "Recovered") : item("tt1", "Understudy")],
    }));
    renderShelf();
    expect(await screen.findByText("Recovered")).toBeInTheDocument();
  });

  /*
   * The counts live in the announced name rather than in the label. A segmented
   * control is a row of equal-width peers, and labels each carrying a
   * variable number is how that row starts wrapping on a 320px phone — but the
   * count is the reason an empty kind can be disabled rather than hidden, so it
   * has to still be *said*.
   */
  it("counts each kind in what the filter announces, so a disabled one is explained", async () => {
    getListItems.mockResolvedValue({
      items: [item("tt1", "Understudy"), item("tt2", "Cold Harbour", { type: "series" })],
    });
    renderShelf();

    const filters = within(await screen.findByRole("group", { name: "Filter the shelf by kind" })).getAllByRole("button");
    expect(filters.map((button) => button.getAttribute("aria-label"))).toEqual([
      "All, 2 titles",
      "Shows, 1 title",
      "Films, 1 title",
    ]);
    // The visible label leads the announced name, which is what SC 2.5.3 asks.
    expect(filters.map((button) => button.textContent)).toEqual(["All", "Shows", "Films"]);
  });

  /*
   * The filter row is a group of toggle buttons rather than a `tablist`: it has
   * no roving tabindex, no arrow-key navigation and no single panel to control,
   * and the Settings page's tab strip — which has all three — is the standard
   * this repo holds the role to.
   */
  it("says which filter is on with aria-pressed, not with a role it doesn't honour", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({
      items: [item("tt1", "Understudy"), item("tt2", "Cold Harbour", { type: "series" })],
    });
    renderShelf();

    expect(screen.queryAllByRole("tab")).toHaveLength(0);
    expect(await screen.findByRole("button", { name: /^All/ })).toHaveAttribute("aria-pressed", "true");

    await user.click(screen.getByRole("button", { name: /^Shows/ }));

    expect(screen.getByRole("button", { name: /^Shows/ })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: /^All/ })).toHaveAttribute("aria-pressed", "false");
  });

  /*
   * The in-progress feed is series progress, not list membership, so a show
   * watched through a webhook and never added to a list lives only in the block
   * at the top. Counting the grid alone left the Shows filter reading 0 —
   * and disabled — with shows visible above it.
   */
  it("counts what is on the page, including a show that is in no list", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    getSeriesProgress.mockResolvedValue([series()]);
    renderShelf();

    await screen.findByText("The Long Shore");
    expect(screen.getByRole("button", { name: "Shows, 1 title" })).toBeEnabled();
  });

  it("narrows the grid to one kind, and says so in the URL so the view can be linked", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({
      items: [item("tt1", "Understudy"), item("tt2", "Cold Harbour", { type: "series" })],
    });
    renderShelf();

    await user.click(await screen.findByRole("button", { name: /^Shows/ }));

    expect(screen.queryByText("Understudy")).not.toBeInTheDocument();
    expect(screen.getByText("Cold Harbour")).toBeInTheDocument();
  });

  it("opens on the kind the URL names", async () => {
    getListItems.mockResolvedValue({
      items: [item("tt1", "Understudy"), item("tt2", "Cold Harbour", { type: "series" })],
    });
    renderShelf("/?kind=show");

    expect(await screen.findByText("Cold Harbour")).toBeInTheDocument();
    expect(screen.queryByText("Understudy")).not.toBeInTheDocument();
  });

  it("disables a filter with nothing behind it instead of hiding it and moving the others", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf();

    expect(await screen.findByRole("button", { name: /^Shows/ })).toBeDisabled();
    expect(screen.getByRole("button", { name: /^Films/ })).toBeEnabled();
  });

  it("measures a show in episodes — a tick each, with the watched ones filled", async () => {
    getSeriesProgress.mockResolvedValue([series()]);
    const { container } = renderShelf();

    await screen.findByText("The Long Shore");
    const ticks = container.querySelectorAll('[role="progressbar"] > span.flex-1');
    expect(ticks).toHaveLength(8);
    expect([...ticks].filter((tick) => (tick as HTMLElement).classList.contains("bg-accent-500"))).toHaveLength(3);
    // Nothing on the card writes the count out in words — the ticks are the
    // count — so the ruler is the only thing that can say it.
    expect(screen.getByRole("progressbar")).toHaveAccessibleName("Season 3: 3 of 8 episodes watched");
  });

  it("does not repeat what is in progress down in the grid below it", async () => {
    getSeriesProgress.mockResolvedValue([series()]);
    renderShelf();

    await screen.findByRole("region", { name: "Up next" });
    expect(screen.getAllByText("The Long Shore")).toHaveLength(1);
  });

  it("marks the next episode from the row, then asks only for progress again — two requests", async () => {
    const user = userEvent.setup();
    getAllListItems.mockResolvedValue({ items: [] });
    getSeriesProgress.mockResolvedValue([series()]);
    markNextEpisodeWatched.mockResolvedValue(undefined);
    renderShelf();

    await user.click(await screen.findByRole("button", { name: /Mark watched: S3 E4 of The Long Shore/i }));
      await user.click(await screen.findByRole("button", { name: "Just now" }));

    await waitFor(() => expect(markNextEpisodeWatched).toHaveBeenCalledWith("tt9", { watchedAt: expect.any(String) }));
    await waitFor(() => expect(getSeriesProgress).toHaveBeenCalledTimes(2));
    // Nothing else the page opened with is asked again.
    for (const fn of [getLists, getAllListItems, getCheckin, getWatchHistory, getPlayback]) {
      expect(fn).toHaveBeenCalledTimes(1);
    }
  });

  // #1100: closing a panel that only showed a title used to send all six of
  // the page's opening requests again.
  it("reloads on closing the panel only when the panel changed something", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf();
    await user.click(await screen.findByRole("button", { name: "Open details for Understudy" }));
    await screen.findByText("Detail panel: Understudy");
    const calls = getAllListItems.mock.calls.length;

    await user.click(screen.getByRole("button", { name: "close panel" }));
    await waitFor(() => expect(screen.queryByText("Detail panel: Understudy")).toBeNull());
    expect(getAllListItems.mock.calls.length).toBe(calls);

    await user.click(screen.getByRole("button", { name: "Open details for Understudy" }));
    await screen.findByText("Detail panel: Understudy");
    writes.count += 1;
    await user.click(screen.getByRole("button", { name: "close panel" }));
    await waitFor(() => expect(getAllListItems.mock.calls.length).toBe(calls + 1));
  });

  it("opens the media panel for a title", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf();

    await user.click(await screen.findByRole("button", { name: "Open details for Understudy" }));
    expect(await screen.findByText("Detail panel: Understudy")).toBeInTheDocument();
  });

  // Where a genre on the Stats page lands.
  it("narrows the library to a genre named in the URL, and lets it go again", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({
      items: [
        item("tt1", "Understudy", { metadata: { name: "Understudy", poster: null, year: 2019, genres: ["Drama"], rating: null } }),
        item("tt2", "Nightjar", { metadata: { name: "Nightjar", poster: null, year: 2019, genres: ["Horror"], rating: null } }),
      ],
    });
    renderShelf("/?genre=drama");

    expect(await screen.findByRole("button", { name: "Open details for Understudy" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Open details for Nightjar" })).toBeNull();

    await user.click(screen.getByRole("button", { name: "Show every genre" }));
    expect(await screen.findByRole("button", { name: "Open details for Nightjar" })).toBeInTheDocument();
  });

  it("points at Search when the shelf has nothing in the genre", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    renderShelf("/?genre=Western");

    expect(await screen.findByRole("link", { name: "Browse Western in Search" })).toHaveAttribute(
      "href",
      "/search?genre=Western"
    );
  });

  it("browses a show's genre under Search's name for it, and offers none Search lacks (#1101)", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    const { unmount } = renderShelf("/?genre=Sci-Fi%20%26%20Fantasy");
    expect(await screen.findByRole("link", { name: "Browse Sci-Fi in Search" })).toHaveAttribute("href", "/search?genre=Sci-Fi");
    unmount();

    renderShelf("/?genre=Soap");
    expect(await screen.findByText(/Nothing on the shelf in Soap/)).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /in Search/ })).toBeNull();
  });

  // "2 titles · 1 kind" summed the Library and what is in progress, so it never
  // matched the Library's count, and "kind" is the schema's word.
  it("leaves the totals to the Library's own header", async () => {
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy"), item("tt2", "Nightjar")] });
    renderShelf();

    expect(await screen.findByRole("heading", { name: /Library/ })).toHaveTextContent("Library 2");
    expect(screen.queryByText(/\btitles? ·|\bkinds?\b/)).not.toBeInTheDocument();
  });

  it("filters the library by title, forgiving case and accents", async () => {
    const user = userEvent.setup();
    getListItems.mockResolvedValue({ items: [item("tt1", "Amélie"), item("tt2", "Nightjar")] });
    renderShelf();
    await screen.findByText("Nightjar");

    await user.type(screen.getByRole("searchbox", { name: "Filter the library by title" }), "amel");

    expect(screen.getByText("Amélie")).toBeInTheDocument();
    expect(screen.queryByText("Nightjar")).not.toBeInTheDocument();

    await user.clear(screen.getByRole("searchbox", { name: "Filter the library by title" }));
    await user.type(screen.getByRole("searchbox", { name: "Filter the library by title" }), "zzz");
    expect(screen.getByText(/Nothing in the library called “zzz”/)).toHaveAttribute("role", "status");
    expect(screen.getByRole("link", { name: "Search for it" })).toHaveAttribute("href", "/search?q=zzz");
  });

  // Up next is tonight's: a show nobody has touched in two months waits,
  // folded, under Paused rather than taking a place in the rail.
  it("folds a show untouched for two months under Paused", async () => {
    const longAgo = new Date(Date.now() - 90 * 24 * 60 * 60 * 1000).toISOString();
    getSeriesProgress.mockResolvedValue([
      series({ imdbId: "tt1", name: "Tonight's Show", lastWatchedAt: new Date().toISOString() }),
      series({ imdbId: "tt2", name: "Old Flame", lastWatchedAt: longAgo }),
    ]);
    renderShelf();

    expect(await screen.findByText("Tonight's Show")).toBeInTheDocument();
    const paused = screen.getByText("Paused").closest("details");
    expect(paused).not.toBeNull();
    expect(paused).not.toHaveAttribute("open");
    expect(within(paused!).getByText("Old Flame")).toBeInTheDocument();
  });

  it("offers somewhere to go rather than an empty grid when nothing is tracked yet", async () => {
    renderShelf();

    expect(await screen.findByText("Nothing on the shelf yet")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Search" })).toHaveAttribute("href", "/search");
    expect(screen.queryByRole("group", { name: "Filter the shelf by kind" })).toBeNull();
  });

  // #533: the first screen after setup has artwork on it.
  it("opens an empty shelf on trending artwork, each title one tap from the watchlist", async () => {
    const user = userEvent.setup();
    getLists.mockResolvedValue({ lists: [{ ...list("wl", "Watchlist"), kind: "watchlist", itemCount: 0 }] });
    getTrending.mockImplementation((type) =>
      Promise.resolve({
        metas:
          type === "movie"
            ? [{ id: "tt10", type: "movie", name: "Lanterns", poster: "https://image.tmdb.org/t/p/w500/a.jpg", year: 2026 }]
            : [{ id: "tt20", type: "series", name: "Tidewater", poster: "https://image.tmdb.org/t/p/w500/b.jpg", year: 2025 }],
      })
    );
    renderShelf();

    expect(await screen.findByRole("heading", { name: "Start your shelf" })).toBeInTheDocument();
    expect(screen.queryByText("Nothing on the shelf yet")).toBeNull();
    await user.click(await screen.findByRole("button", { name: "Add Tidewater to your Watchlist" }));

    expect(addToList).toHaveBeenCalledWith("wl", { type: "series", imdbId: "tt20", title: "Tidewater" });
    expect(await screen.findByRole("button", { name: "Tidewater is on your Watchlist" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "Show my shelf" })).toBeInTheDocument();
  });

  // #1100: a reload under the starter (a title added from its panel) used to
  // find one title on the shelf and swap the starter out mid-pick.
  it("keeps the starter through a reload until Show my shelf", async () => {
    const user = userEvent.setup();
    getLists.mockResolvedValue({ lists: [{ ...list("wl", "Watchlist"), kind: "watchlist", itemCount: 0 }] });
    getTrending.mockImplementation((type) =>
      Promise.resolve({
        metas:
          type === "movie"
            ? [{ id: "tt10", type: "movie", name: "Lanterns", poster: "https://image.tmdb.org/t/p/w500/a.jpg", year: 2026 }]
            : [{ id: "tt20", type: "series", name: "Tidewater", poster: "https://image.tmdb.org/t/p/w500/b.jpg", year: 2025 }],
      })
    );
    renderShelf();
    await screen.findByRole("heading", { name: "Start your shelf" });
    await user.click(await screen.findByRole("button", { name: "Add Tidewater to your Watchlist" }));
    await screen.findByRole("button", { name: "Show my shelf" });

    // Opening a title and adding it from the panel reloads the page on
    // close; the shelf now answers with a title, and the starter stays up.
    getListItems.mockResolvedValue({ items: [item("tt10", "Lanterns")] });
    await user.click(screen.getByRole("button", { name: "Open details for Lanterns" }));
    await screen.findByText("Detail panel: Lanterns");
    writes.count += 1;
    const listCalls = getAllListItems.mock.calls.length;
    await user.click(screen.getByRole("button", { name: "close panel" }));
    await waitFor(() => expect(getAllListItems.mock.calls.length).toBeGreaterThan(listCalls));
    await waitFor(() => expect(screen.queryByText("Detail panel: Lanterns")).toBeNull());
    expect(screen.getByRole("heading", { name: "Start your shelf" })).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Show my shelf" }));
    expect(await screen.findByRole("button", { name: "Open details for Lanterns" })).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Start your shelf" })).toBeNull();
  });

  it("offers a retry when the shelf itself fails, rather than a blank page", async () => {
    const user = userEvent.setup();
    getLists.mockRejectedValueOnce(new Error("API down"));
    renderShelf();

    // By text rather than by role: the toast provider keeps two empty live
    // regions mounted, one of which is also role="alert".
    expect(await screen.findByText("Couldn't load your shelf. Try again in a moment.")).toBeInTheDocument();

    getLists.mockResolvedValue({ lists: [list("l1", "Watchlist")] });
    getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("Understudy")).toBeInTheDocument();
  });

  // #509: after a 429 with nothing cached the page used to say "0 titles",
  // show the raw "Too Many Requests", and offer the first-run empty state all
  // at once — which reads as a library that has been emptied.
  it("shows only the error when the shelf fails with nothing to fall back on", async () => {
    getLists.mockRejectedValueOnce(new ApiError("Too Many Requests", 429));
    renderShelf();

    // #976: a rate limit says to slow down, not that the shelf failed to load.
    expect(await screen.findByText("Slow down — too many requests in a short time. Try again in a moment.")).toBeInTheDocument();
    expect(screen.queryByText("Too Many Requests")).toBeNull();
    expect(screen.queryByText("Nothing on the shelf yet")).toBeNull();
    expect(screen.queryByText(/0 titles/)).toBeNull();
    expect(screen.queryByRole("link", { name: "Connect a source" })).toBeNull();
    expect(screen.getAllByRole("button", { name: "Retry" })).toHaveLength(1);
  });

  /*
   * Lists and History used to be a row of links in this header, level
   * with the subtitle and on one screen out of nine. They are the rail's
   * "Manage" group now, and the tab bar's "More" sheet on a phone — see
   * SIDEBAR_MANAGE_ITEMS. The page keeps no nav of its own.
   */
  it("carries no navigation of its own — the shell owns every destination", async () => {
    renderShelf();

    await screen.findByRole("heading", { name: "Shelf" });
    expect(screen.queryByRole("navigation")).toBeNull();
  });

  describe("Up next", () => {
    const upNext = () => screen.findByRole("region", { name: "Up next" });

    it("shows what was paused part-way through, with the time left", async () => {
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf();

      const section = await upNext();
      expect(within(section).getByText("Understudy")).toBeInTheDocument();
      expect(within(section).getByText("72 min left")).toBeInTheDocument();
    });

    // #508: Continue Watching and Up Next were two rows; a resume point is
    // simply first in one.
    it("is one row, led by the resume point, with the next episodes after it", async () => {
      getPlayback.mockResolvedValue({ playback: [paused()] });
      getSeriesProgress.mockResolvedValue([series(), series({ imdbId: "tt8", name: "Tidewater" })]);
      renderShelf();

      const section = await upNext();
      expect(screen.getAllByRole("heading", { level: 2 }).map((h) => h.textContent)).not.toContain("Continue Watching");
      const opens = within(section)
        .getAllByRole("button", { name: /^Open details for/ })
        .map((b) => b.getAttribute("aria-label"));
      expect(opens).toEqual([
        "Open details for Understudy",
        "Open details for The Long Shore",
        "Open details for Tidewater",
      ]);
      // The lead is drawn on its own; the rest are a rail.
      const rail = within(section).getByRole("list", { name: "More to pick up" });
      expect(within(rail).getAllByRole("listitem")).toHaveLength(2);
    });

    // #1091: the rail is a `CarouselTrack`, as Discover's rows are.
    it("fades the rail's edges and keeps it one Tab stop", async () => {
      getSeriesProgress.mockResolvedValue([
        series(),
        series({ imdbId: "tt8", name: "Tidewater" }),
        series({ imdbId: "tt7", name: "Low Country" }),
      ]);
      renderShelf();

      const section = await upNext();
      const rail = within(section).getByRole("list", { name: "More to pick up" });
      const track = rail.parentElement!;
      expect(track.querySelector("[data-carousel-fade='left']")).not.toBeNull();
      expect(track.querySelector("[data-carousel-fade='right']")).not.toBeNull();
      await waitFor(() => {
        const stops = [...rail.querySelectorAll<HTMLElement>("button, a[href]")].filter((el) => el.tabIndex === 0);
        expect(stops).toHaveLength(1);
      });
      expect(within(section).getByRole("button", { name: "Scroll Up next left", hidden: true })).toBeInTheDocument();
    });

    it("draws a single item as the lead alone, not as one card in a grid", async () => {
      getSeriesProgress.mockResolvedValue([series()]);
      renderShelf();

      const section = await upNext();
      expect(within(section).getByText("The Long Shore")).toBeInTheDocument();
      expect(within(section).queryByRole("list")).toBeNull();
    });

    it("draws no row at all when nothing is in progress", async () => {
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      renderShelf();

      await screen.findByText("Nightjar");
      expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument();
    });

    it("keeps a paused film out of the Library grid below", async () => {
      getListItems.mockResolvedValue({ items: [item("tt1", "Understudy")] });
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf();

      await upNext();
      expect(screen.getAllByText("Understudy")).toHaveLength(1);
    });

    it("shows a paused episode once, rather than also as the show's next episode", async () => {
      getSeriesProgress.mockResolvedValue([series()]);
      getPlayback.mockResolvedValue({
        playback: [paused({ type: "episode", imdbId: "tt9", season: 3, episode: 4, name: "The Long Shore" })],
      });
      renderShelf();

      await upNext();
      expect(screen.getAllByText("The Long Shore")).toHaveLength(1);
      expect(screen.getByRole("button", { name: "Mark watched: S3 E4 of The Long Shore" })).toBeInTheDocument();
    });

    it("follows the kind filter like the library", async () => {
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf("/?kind=show");

      await waitFor(() => expect(getPlayback).toHaveBeenCalled());
      expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument();
    });

    it("marks the paused episode watched, clears the point, and asks only for progress again", async () => {
      const user = userEvent.setup();
      getPlayback.mockResolvedValue({
        playback: [paused({ type: "episode", imdbId: "tt9", season: 2, episode: 7, name: "The Long Shore" })],
      });
      renderShelf();

      await user.click(await screen.findByRole("button", { name: "Mark watched: S2 E7 of The Long Shore" }));
      await user.click(await screen.findByRole("button", { name: "Just now" }));

      await waitFor(() =>
        expect(logWatch).toHaveBeenCalledWith(
          expect.objectContaining({ type: "episode", imdbId: "tt9", seriesImdbId: "tt9", season: 2, episode: 7 })
        )
      );
      await waitFor(() => expect(deletePlayback).toHaveBeenCalledWith("p1"));
      await waitFor(() => expect(getSeriesProgress).toHaveBeenCalledTimes(2));
      expect(getPlayback).toHaveBeenCalledTimes(1);
      expect(getAllListItems).toHaveBeenCalledTimes(1);
      await waitFor(() =>
        expect(screen.queryByRole("button", { name: "Mark watched: S2 E7 of The Long Shore" })).not.toBeInTheDocument()
      );
    });

    it("takes the card off at once when the watch is queued offline", async () => {
      const user = userEvent.setup();
      getPlayback.mockResolvedValue({ playback: [paused()] });
      logWatch.mockRejectedValue(new OfflineWriteQueuedError());
      renderShelf();

      await user.click(await screen.findByRole("button", { name: "Mark watched: Understudy" }));
      await user.click(await screen.findByRole("button", { name: "Just now" }));

      await waitFor(() => expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument());
      expect(await screen.findByText(/Saved offline/)).toBeInTheDocument();
      expect(deletePlayback).not.toHaveBeenCalled();
    });

    it("removes a title without logging it, and Undo puts the same position back", async () => {
      const user = userEvent.setup();
      const point = paused();
      getPlayback.mockResolvedValue({ playback: [point] });
      // What the API actually answers: the saved point, without the title and
      // poster the list endpoint joins in.
      const saved: Partial<PlaybackProgress> = { ...point, id: "p2" };
      delete saved.name;
      delete saved.poster;
      savePlayback.mockResolvedValue({ playback: saved as PlaybackProgress });
      renderShelf();

      await user.click(await screen.findByRole("button", { name: "Remove Understudy from Up next" }));

      await waitFor(() => expect(deletePlayback).toHaveBeenCalledWith("p1"));
      expect(logWatch).not.toHaveBeenCalled();
      await waitFor(() => expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument());

      await user.click(await screen.findByRole("button", { name: "Undo" }));

      await waitFor(() =>
        expect(savePlayback).toHaveBeenCalledWith(
          expect.objectContaining({ type: "movie", imdbId: "tt1", progress: 40, positionSeconds: 2_880 })
        )
      );
      const section = await upNext();
      expect(within(section).getByText("Understudy")).toBeInTheDocument();
    });

    // #1735: the lead is the page's largest picture, and the library its slowest answer.
    it("is drawn before the library answers on a first visit, which is said to be loading", async () => {
      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf();

      expect(await screen.findByText("Understudy")).toBeInTheDocument();
      expect(screen.getByText("Loading your library…")).toBeInTheDocument();
      expect(screen.queryByRole("region", { name: /^Library/ })).toBeNull();

      answer({ items: [item("tt2", "Nightjar")] });
      expect(await screen.findByText("Nightjar")).toBeInTheDocument();
      expect(screen.queryByText("Loading your library…")).toBeNull();
      expect(screen.getByText("Understudy")).toBeInTheDocument();
    });

    it("waits for the library when one of its own questions failed", async () => {
      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      getPlayback.mockResolvedValue({ playback: [paused()] });
      getSeriesProgress.mockRejectedValue(new Error("nope"));
      renderShelf();

      await waitFor(() => expect(getSeriesProgress).toHaveBeenCalled());
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 0));
      });
      expect(screen.queryByText("Understudy")).toBeNull();

      answer({ items: [] });
      expect(await screen.findByText("Understudy")).toBeInTheDocument();
    });

    it("keeps the watched marks when a title is dismissed before the library answered", async () => {
      const user = userEvent.setup();
      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      getPlayback.mockResolvedValueOnce({ playback: [paused()] });
      getWatchedTitles.mockResolvedValue({ movies: ["tt2"], series: [] });
      renderShelf("/?unwatched=1");
      await user.click(await screen.findByRole("button", { name: "Remove Understudy from Up next" }));
      await waitFor(() => expect(deletePlayback).toHaveBeenCalledWith("p1"));

      answer({ items: [item("tt2", "Seen Already"), item("tt3", "Nightjar")] });
      const library = await screen.findByRole("region", { name: /^Library/ });
      expect(await within(library).findByText("Nightjar")).toBeInTheDocument();
      expect(within(library).queryByText("Seen Already")).toBeNull();
    });

    it("comes back with Undo when its one title was dismissed before an empty library answered", async () => {
      const user = userEvent.setup();
      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      getPlayback.mockResolvedValueOnce({ playback: [paused()] });
      savePlayback.mockResolvedValue({ playback: paused({ id: "p2" }) });
      renderShelf();
      await user.click(await screen.findByRole("button", { name: "Remove Understudy from Up next" }));
      await waitFor(() => expect(deletePlayback).toHaveBeenCalledWith("p1"));
      answer({ items: [] });
      expect(await screen.findByText("Nothing on the shelf yet")).toBeInTheDocument();

      await user.click(screen.getByRole("button", { name: "Undo" }));
      expect(await screen.findByRole("button", { name: "Remove Understudy from Up next" })).toBeInTheDocument();
      expect(screen.queryByText("Nothing on the shelf yet")).toBeNull();
    });

    it("doesn't wait for the library because the last watch couldn't be read", async () => {
      getAllListItems.mockReturnValue(new Promise(() => {}));
      getWatchHistory.mockRejectedValue(new Error("nope"));
      // Answered after the history has failed.
      getPlayback.mockImplementation(async () => {
        await new Promise((resolve) => setTimeout(resolve, 20));
        return { playback: [paused()] };
      });
      renderShelf();
      expect(await screen.findByText("Understudy")).toBeInTheDocument();
      expect(screen.getByText("Loading your library…")).toBeInTheDocument();
    });

    it("changes only with the whole load once the page has been drawn", async () => {
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      getPlayback.mockResolvedValueOnce({ playback: [paused()] });
      renderShelf();
      await screen.findByText("Nightjar");
      expect(screen.getByText("Understudy")).toBeInTheDocument();

      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      let pulled: Promise<unknown> | void;
      await act(async () => {
        pulled = currentRefresh()?.();
        await new Promise((resolve) => setTimeout(resolve, 20));
      });
      expect(getPlayback).toHaveBeenCalledTimes(2);
      expect(screen.getByText("Understudy")).toBeInTheDocument();

      await act(async () => {
        answer({ items: [item("tt2", "Nightjar")] });
        await pulled;
      });
      expect(screen.queryByText("Understudy")).toBeNull();
    });

    it("stays, with the error, when the library then fails, and says nothing about an empty one", async () => {
      let fail!: (error: Error) => void;
      getAllListItems.mockReturnValue(new Promise((_, reject) => (fail = reject)));
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf();
      expect(await screen.findByText("Understudy")).toBeInTheDocument();

      fail(new Error("API down"));
      expect(await screen.findByText("Couldn't load your shelf. Try again in a moment.")).toBeInTheDocument();
      expect(screen.getByText("Understudy")).toBeInTheDocument();
      expect(screen.queryByText("Loading your library…")).toBeNull();
      expect(screen.queryByRole("region", { name: /^Library/ })).toBeNull();
      expect(screen.queryByText("Nothing on the shelf yet")).toBeNull();
    });

    it("doesn't bring back a title marked watched before the library answered", async () => {
      const user = userEvent.setup();
      let answer!: (value: { items: ListItemWithMeta[] }) => void;
      getAllListItems.mockReturnValue(new Promise((resolve) => (answer = resolve)));
      getPlayback.mockResolvedValueOnce({ playback: [paused()] });
      renderShelf();
      await user.click(await screen.findByRole("button", { name: "Mark watched: Understudy" }));
      await user.click(await screen.findByRole("button", { name: "Just now" }));
      await waitFor(() => expect(logWatch).toHaveBeenCalled());
      await waitFor(() => expect(screen.queryByRole("region", { name: "Up next" })).toBeNull());

      answer({ items: [item("tt2", "Nightjar")] });
      expect(await screen.findByText("Nightjar")).toBeInTheDocument();
      expect(screen.queryByRole("region", { name: "Up next" })).toBeNull();
    });

    it("keeps the shelf up when resume points fail to load", async () => {
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      getPlayback.mockRejectedValue(new Error("nope"));
      renderShelf();

      expect(await screen.findByText("Nightjar")).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    });
  });

  describe("Library controls", () => {
    const libraryOrder = () =>
      within(screen.getByRole("region", { name: /^Library/ }))
        .getAllByRole("button", { name: /^Open details for/ })
        .map((b) => b.getAttribute("aria-label")!.replace("Open details for ", ""));

    beforeEach(() => {
      getListItems.mockResolvedValue({
        items: [
          item("tt1", "Bravo", { addedAt: "2026-03-01T00:00:00.000Z", metadata: { name: "Bravo", poster: null, year: 1999, genres: [], rating: null } }),
          item("tt2", "Alpha", { addedAt: "2026-05-01T00:00:00.000Z", metadata: { name: "Alpha", poster: null, year: 2010, genres: [], rating: null } }),
          item("tt3", "Charlie", { addedAt: "2026-01-01T00:00:00.000Z", metadata: { name: "Charlie", poster: null, year: 2021, genres: [], rating: null } }),
        ],
      });
    });

    it("sorts for real, and keeps the sort in the URL", async () => {
      const user = userEvent.setup();
      renderShelf();
      await screen.findByText("Alpha");
      expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]);

      await user.selectOptions(screen.getByRole("combobox", { name: "Sort the library" }), "year");

      await waitFor(() => expect(libraryOrder()).toEqual(["Charlie", "Alpha", "Bravo"]));
    });

    it("sorts by the profile's own ratings, fetched only when asked for, and shows them", async () => {
      getEveryRating.mockImplementation(async (type) => ({
        ratings: type === "movie" ? [{ imdbId: "tt1", type: "movie", rating: 9, ratedAt: "2026-01-01T00:00:00.000Z" }] : [],
      }));
      renderShelf("/?sort=rating");

      await waitFor(() => expect(libraryOrder()[0]).toBe("Bravo"));
      // Every rating of each kind, not the newest 200 (#1103).
      expect(getEveryRating).toHaveBeenCalledWith("movie");
      expect(getEveryRating).toHaveBeenCalledWith("series");
      expect(screen.getByRole("img", { name: /your rating: 4\.5/i })).toBeInTheDocument();
    });

    it("says when the ratings couldn't be loaded, and sorts by them once a retry works", async () => {
      getEveryRating.mockRejectedValueOnce(new Error("offline"));
      renderShelf("/?sort=rating");

      const alert = await screen.findByText(/couldn't load your ratings/i);
      expect(alert).toBeInTheDocument();
      getEveryRating.mockImplementation(async (type) => ({
        ratings: type === "movie" ? [{ imdbId: "tt1", type: "movie", rating: 9, ratedAt: "2026-01-01T00:00:00.000Z" }] : [],
      }));
      await userEvent.click(screen.getByRole("button", { name: "Retry" }));

      await waitFor(() => expect(libraryOrder()[0]).toBe("Bravo"));
      expect(screen.queryByText(/couldn't load your ratings/i)).not.toBeInTheDocument();
    });

    it("doesn't fetch ratings for the default order", async () => {
      renderShelf();
      await screen.findByText("Alpha");
      expect(getEveryRating).not.toHaveBeenCalled();
    });

    it("narrows the library to one list", async () => {
      const user = userEvent.setup();
      getLists.mockResolvedValue({ lists: [list("l1", "Watchlist"), list("l2", "Noir")] });
      getListItems.mockImplementation(async (id) => ({
        items: id === "l2" ? [item("tt4", "Detour", { listId: "l2" })] : [item("tt2", "Alpha")],
      }));
      renderShelf();
      await screen.findByText("Detour");

      // #1207: the default is everything saved, not "lists" — the grid is the Library.
      const filter = screen.getByRole("combobox", { name: "Show one list" });
      expect(filter).toHaveDisplayValue("All saved titles");
      expect(screen.getByRole("heading", { name: /^Library/ })).toBeInTheDocument();
      await user.selectOptions(filter, "l2");

      await waitFor(() => expect(libraryOrder()).toEqual(["Detour"]));
    });

    // #1105
    describe("the Unwatched toggle", () => {
      beforeEach(() => {
        // Bravo is a film seen; Charlie's show has one episode watched.
        getListItems.mockResolvedValue({
          items: [
            item("tt1", "Bravo"),
            item("tt2", "Alpha", { addedAt: "2026-05-01T00:00:00.000Z" }),
            item("tt3", "Charlie", { type: "series" }),
          ],
        });
        getWatchedTitles.mockResolvedValue({ movies: ["tt1"], series: ["tt3"] });
      });

      it("hides every watched film and started show, and brings them back", async () => {
        const user = userEvent.setup();
        renderShelf();
        await screen.findByText("Alpha");
        const toggle = screen.getByRole("button", { name: "Unwatched" });
        expect(toggle).toHaveAttribute("aria-pressed", "false");

        await user.click(toggle);

        expect(toggle).toHaveAttribute("aria-pressed", "true");
        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha"]));
        // The header counts what is shown.
        expect(screen.getByRole("heading", { name: "Library 1" })).toBeInTheDocument();

        await user.click(toggle);
        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]));
      });

      it("is read from the URL, so it survives a reload", async () => {
        renderShelf("/?unwatched=1");
        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha"]));
        expect(screen.getByRole("button", { name: "Unwatched" })).toHaveAttribute("aria-pressed", "true");
      });

      it("says so when it hides everything, and offers to turn itself off", async () => {
        const user = userEvent.setup();
        getWatchedTitles.mockResolvedValue({ movies: ["tt1", "tt2"], series: ["tt3"] });
        renderShelf("/?unwatched=1");

        expect(await screen.findByText(/You’ve watched everything here/)).toBeInTheDocument();
        await user.click(screen.getByRole("button", { name: "Show watched titles too" }));

        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]));
        expect(screen.getByRole("button", { name: "Unwatched" })).toHaveAttribute("aria-pressed", "false");
      });
    });

    // #1117: what a tag in Settings -> Tags links to.
    describe("?tag=", () => {
      const TAG = "22222222-2222-4222-8222-222222222222";

      beforeEach(() => {
        getTags.mockResolvedValue({ tags: [{ id: TAG, name: "comfort", createdAt: "2026-01-01T00:00:00.000Z", itemCount: 2 }] });
        // tt3 is tagged as an episode, which has no card: the film tt3 isn't it.
        getTagItems.mockResolvedValue({
          items: [
            { type: "movie", imdbId: "tt1" },
            { type: "episode", imdbId: "tt3" },
          ],
        });
      });

      it("shows only the tagged titles, names the tag on a chip, and lets it go again", async () => {
        const user = userEvent.setup();
        renderShelf(`/?tag=${TAG}`);

        const chipOff = await screen.findByRole("button", { name: "Stop showing only comfort" });
        await waitFor(() => expect(libraryOrder()).toEqual(["Bravo"]));
        expect(getTagItems).toHaveBeenCalledWith(TAG);

        await user.click(chipOff);
        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]));
        expect(screen.queryByText("comfort")).toBeNull();
      });

      it("combines with a list", async () => {
        getLists.mockResolvedValue({ lists: [list("l1", "Watchlist"), list("l2", "Noir")] });
        getListItems.mockImplementation(async (id) => ({
          items: id === "l2" ? [item("tt4", "Detour", { listId: "l2" })] : [item("tt1", "Bravo"), item("tt2", "Alpha")],
        }));
        getTagItems.mockResolvedValue({
          items: [
            { type: "movie", imdbId: "tt1" },
            { type: "movie", imdbId: "tt4" },
          ],
        });
        renderShelf(`/?tag=${TAG}&list=l2`);

        await screen.findByRole("button", { name: "Stop showing only comfort" });
        await waitFor(() => expect(libraryOrder()).toEqual(["Detour"]));
      });

      it("lets go of a tag that isn't the profile's", async () => {
        getTagItems.mockRejectedValue(new ApiError("That isn't on the server.", 404));
        renderShelf("/?tag=33333333-3333-4333-8333-333333333333");

        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]));
        expect(screen.queryByRole("button", { name: /Stop showing only/ })).toBeNull();
      });

      it("says a tag couldn't be loaded, not that nothing has it, and tries again", async () => {
        const user = userEvent.setup();
        getTagItems.mockRejectedValueOnce(new Error("offline"));
        renderShelf(`/?tag=${TAG}`);

        expect(await screen.findByText(/Couldn't load this tag/)).toBeTruthy();
        expect(screen.queryByText(/Nothing else under this filter/)).toBeNull();

        await user.click(screen.getByRole("button", { name: "Retry" }));
        await screen.findByRole("button", { name: "Stop showing only comfort" });
        await waitFor(() => expect(libraryOrder()).toEqual(["Bravo"]));
        expect(screen.queryByText(/Couldn't load this tag/)).toBeNull();
      });

      it("lets go of a tag that couldn't be loaded", async () => {
        const user = userEvent.setup();
        getTagItems.mockRejectedValue(new Error("offline"));
        renderShelf(`/?tag=${TAG}`);

        await user.click(await screen.findByRole("button", { name: "Show all titles" }));
        await waitFor(() => expect(libraryOrder()).toEqual(["Alpha", "Bravo", "Charlie"]));
        expect(screen.queryByText(/Couldn't load this tag/)).toBeNull();
      });
    });
  });

  // #1082: the lead of Up next is a full-width band, and with nothing in
  // progress the band still leads.
  describe("the hero", () => {
    const watchlist: CatalogList = { id: "wl", name: "Watchlist", kind: "watchlist", itemCount: 1 };

    it("leads with what is in progress: where you are, the ruler, Mark watched and Details", async () => {
      const user = userEvent.setup();
      getSeriesProgress.mockResolvedValue([series()]);
      renderShelf();

      const section = await screen.findByRole("region", { name: "Up next" });
      expect(within(section).getByText("S3 E4 of 8")).toBeInTheDocument();
      expect(within(section).getByRole("progressbar")).toHaveAccessibleName("Season 3: 3 of 8 episodes watched");
      expect(within(section).getByRole("button", { name: "Mark watched: S3 E4 of The Long Shore" })).toHaveTextContent(
        "Mark watched"
      );

      await user.click(within(section).getByRole("button", { name: "Open details for The Long Shore" }));
      expect(await screen.findByText("Detail panel: The Long Shore")).toBeInTheDocument();
    });

    // #1106: the progress feed carries no year or genres; the library row does.
    it("opens an in-progress show that is also in the library with its year and genres", async () => {
      const user = userEvent.setup();
      getSeriesProgress.mockResolvedValue([series()]);
      getListItems.mockResolvedValue({
        items: [
          item("tt9", "The Long Shore", {
            type: "series",
            metadata: { name: "The Long Shore", poster: null, year: 2021, genres: ["Drama"], rating: 7.9 },
          }),
        ],
      });
      renderShelf();

      const section = await screen.findByRole("region", { name: "Up next" });
      await user.click(within(section).getByRole("button", { name: "Open details for The Long Shore" }));
      expect(await screen.findByText("Panel facts: 2021 · Drama")).toBeInTheDocument();
    });

    it("falls back to a title from the watchlist not yet watched", async () => {
      getLists.mockResolvedValue({ lists: [watchlist] });
      getListItems.mockResolvedValue({
        items: [
          item("tt1", "Seen It", { listId: "wl", addedAt: "2026-05-01T00:00:00.000Z" }),
          item("tt2", "Nightjar", { listId: "wl" }),
        ],
      });
      getWatchedTitles.mockResolvedValue({ movies: ["tt1"], series: [] });
      renderShelf();

      const hero = await screen.findByRole("region", { name: "From your Watchlist" });
      expect(within(hero).getByText("Nightjar")).toBeInTheDocument();
      expect(within(hero).getByRole("button", { name: "Mark watched: Nightjar" })).toBeInTheDocument();
      expect(within(hero).queryByText("Seen It")).toBeNull();
      expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument();
    });

    it("falls back to the next thing airing when there is nothing on the watchlist either", async () => {
      const today = new Date();
      const iso = (d: Date) =>
        `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
      const tomorrow = new Date(today.getFullYear(), today.getMonth(), today.getDate() + 1);
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      getCalendar.mockResolvedValue({
        calendar: [
          {
            kind: "episode",
            seriesImdbId: "tt7",
            seriesName: "Harbour Lights",
            poster: null,
            still: null,
            backdrop: null,
            season: 2,
            episode: 5,
            episodeName: "Low Tide",
            airDate: iso(tomorrow),
            airsAt: null,
            watched: false,
            overview: null,
          },
        ],
      });
      renderShelf();

      const hero = await screen.findByRole("region", { name: "Airing next" });
      expect(within(hero).getByText("Harbour Lights")).toBeInTheDocument();
      expect(within(hero).getByText("S2 E5 · Tomorrow")).toBeInTheDocument();
      expect(getCalendar).toHaveBeenCalledTimes(1);
    });

    const dayFromToday = (days: number) => {
      const d = new Date();
      d.setDate(d.getDate() + days);
      return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
    };
    const airingFilm = (name: string, airDate: string, watched = false) => ({
      kind: "movie" as const,
      seriesImdbId: `tt-${name.toLowerCase()}`,
      seriesName: name,
      poster: null,
      still: null,
      backdrop: null,
      season: null,
      episode: null,
      episodeName: null,
      airDate,
      airsAt: null,
      watched,
      overview: null,
    });

    // The kind filter applies before the pick: an earlier film doesn't hide
    // the next episode from the Shows filter.
    it("leads with the next airing of the kind on show", async () => {
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      getCalendar.mockResolvedValue({
        calendar: [
          airingFilm("Arrival", dayFromToday(0)),
          {
            kind: "episode",
            seriesImdbId: "tt7",
            seriesName: "Harbour Lights",
            poster: null,
            still: null,
            backdrop: null,
            season: 2,
            episode: 5,
            episodeName: "Low Tide",
            airDate: dayFromToday(1),
            airsAt: null,
            watched: false,
            overview: null,
          },
        ],
      });
      renderShelf("/?kind=show");

      const hero = await screen.findByRole("region", { name: "Airing next" });
      expect(within(hero).getByText("Harbour Lights")).toBeInTheDocument();
      expect(within(hero).queryByText("Arrival")).toBeNull();
    });

    // The calendar's entries carry their own watched flag, which the page's
    // reload after a panel write doesn't touch.
    it("asks the calendar again after the panel logged the film the hero leads with", async () => {
      const user = userEvent.setup();
      getListItems.mockResolvedValue({ items: [item("tt2", "Nightjar")] });
      getCalendar.mockResolvedValue({ calendar: [airingFilm("Arrival", dayFromToday(1))] });
      renderShelf();

      const hero = await screen.findByRole("region", { name: "Airing next" });
      await user.click(within(hero).getByRole("button", { name: "Open details for Arrival" }));
      await screen.findByText("Detail panel: Arrival");
      getCalendar.mockResolvedValue({ calendar: [airingFilm("Arrival", dayFromToday(1), true)] });
      writes.count += 1;
      await user.click(screen.getByRole("button", { name: "close panel" }));

      await waitFor(() => expect(screen.queryByRole("region", { name: "Airing next" })).not.toBeInTheDocument());
      expect(getCalendar).toHaveBeenCalledTimes(2);
    });

    // Finishing a paused film is a watch: it mustn't come straight back as
    // the watchlist's unwatched pick once Continue watching is empty.
    it("doesn't offer a film just finished from Up next as the watchlist pick", async () => {
      const user = userEvent.setup();
      getLists.mockResolvedValue({ lists: [watchlist] });
      getListItems.mockResolvedValue({ items: [item("tt1", "Understudy", { listId: "wl" })] });
      getPlayback.mockResolvedValue({ playback: [paused()] });
      renderShelf();

      await user.click(await screen.findByRole("button", { name: "Mark watched: Understudy" }));
      await user.click(await screen.findByRole("button", { name: "Just now" }));

      await waitFor(() => expect(deletePlayback).toHaveBeenCalledWith("p1"));
      await waitFor(() => expect(screen.queryByRole("region", { name: "Up next" })).not.toBeInTheDocument());
      expect(screen.queryByRole("region", { name: "From your Watchlist" })).not.toBeInTheDocument();
    });
  });

  // #1089: the library's cells say what you have done with a title and let
  // you act on it without opening it.
  describe("library cells", () => {
    const watchlist: CatalogList = { id: "wl", name: "Watchlist", kind: "watchlist", itemCount: 1 };

    it("marks a watched title, and names the lists a title is in", async () => {
      getLists.mockResolvedValue({ lists: [list("l1", "Noir")] });
      getListItems.mockResolvedValue({ items: [item("tt1", "Detour"), item("tt2", "Laura")] });
      getWatchedTitles.mockResolvedValue({ movies: ["tt1"], series: [] });
      renderShelf();

      const library = await screen.findByRole("region", { name: /^Library/ });
      await waitFor(() => expect(within(library).getAllByText("Watched")).toHaveLength(1));
      expect(within(library).getAllByText("In Noir")).toHaveLength(2);
    });

    it("puts a title on the watchlist from the card's quick actions", async () => {
      const user = userEvent.setup();
      getLists.mockResolvedValue({ lists: [watchlist, list("l1", "Noir")] });
      getListItems.mockImplementation(async (id) => ({
        items: id === "l1" ? [item("tt1", "Detour")] : [],
      }));
      renderShelf();

      const library = await screen.findByRole("region", { name: /^Library/ });
      const actions = await within(library).findByRole("group", { name: "Quick actions for Detour" });
      await user.click(within(actions).getByRole("button", { name: "Add Detour to Watchlist" }));

      await waitFor(() =>
        expect(addToList).toHaveBeenCalledWith("wl", { type: "movie", imdbId: "tt1", title: "Detour" })
      );
      expect(await within(actions).findByRole("button", { name: "Remove Detour from Watchlist" })).toBeInTheDocument();
    });
  });

  // #1090
  describe("select mode", () => {
    const watchlist: CatalogList = { id: "wl", name: "Watchlist", kind: "watchlist", itemCount: 2 };
    const noir: CatalogList = { id: "l2", name: "Noir", kind: "custom", itemCount: 0 };

    beforeEach(() => {
      getLists.mockResolvedValue({ lists: [watchlist, noir] });
      getListItems.mockImplementation(async (id) => ({
        items:
          id === "wl"
            ? [
                item("tt1", "Solaris", { listId: "wl", addedAt: "2026-02-01T00:00:00.000Z" }),
                item("tt2", "Mirror", { listId: "wl" }),
              ]
            : [],
      }));
    });

    const library = () => screen.getByRole("region", { name: /^Library/ });

    async function selectBoth(user: ReturnType<typeof userEvent.setup>) {
      renderShelf();
      await screen.findByText("Solaris");
      await user.click(within(library()).getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("checkbox", { name: "Select Solaris" }));
      await user.click(screen.getByRole("checkbox", { name: "Select Mirror" }));
      return screen.findByRole("toolbar", { name: "Selected titles" });
    }

    it("turns the cards into checkboxes, with a toolbar that counts them", async () => {
      const user = userEvent.setup();
      const toolbar = await selectBoth(user);

      expect(within(toolbar).getByText("2 selected")).toBeInTheDocument();
      // A tap selects rather than opens, and the quick actions step aside.
      expect(within(library()).queryByRole("button", { name: /^Open details for/ })).toBeNull();
      await user.click(within(toolbar).getByRole("button", { name: "Select none" }));
      expect(within(toolbar).getByText("Select titles")).toBeInTheDocument();
      await user.click(within(toolbar).getByRole("button", { name: "Select all" }));
      expect(within(toolbar).getByText("2 selected")).toBeInTheDocument();
    });

    it("adds every selected title to a list at once", async () => {
      const user = userEvent.setup();
      const toolbar = await selectBoth(user);
      const loads = getLists.mock.calls.length;

      await user.click(within(toolbar).getByRole("button", { name: "Add to list…" }));
      await user.click(within(toolbar).getByRole("button", { name: "Noir" }));

      await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
      const [listId, sent] = addToListBulk.mock.calls[0]!;
      expect(listId).toBe("l2");
      expect(sent.map((title) => title.imdbId).sort()).toEqual(["tt1", "tt2"]);
      expect(await screen.findByText("Added 2 titles to Noir")).toBeInTheDocument();
      // The grid is asked for again, and select mode is done.
      await waitFor(() => expect(getLists.mock.calls.length).toBeGreaterThan(loads));
      expect(screen.queryByRole("toolbar", { name: "Selected titles" })).toBeNull();
    });

    it("removes the selection from the Watchlist, and Undo puts it back with its dates", async () => {
      const user = userEvent.setup();
      const toolbar = await selectBoth(user);

      await user.click(within(toolbar).getByRole("button", { name: "Remove from Watchlist" }));

      await waitFor(() => expect(removeFromListBulk).toHaveBeenCalledTimes(1));
      const [listId, sent] = removeFromListBulk.mock.calls[0]!;
      expect(listId).toBe("wl");
      expect(sent.map((title) => title.imdbId).sort()).toEqual(["tt1", "tt2"]);
      expect(await screen.findByText("Removed 2 titles from Watchlist")).toBeInTheDocument();

      await user.click(screen.getByRole("button", { name: "Undo" }));
      await waitFor(() => expect(addToListBulk).toHaveBeenCalledTimes(1));
      const [backTo, restored] = addToListBulk.mock.calls[0]!;
      expect(backTo).toBe("wl");
      expect(restored.find((title) => title.imdbId === "tt1")?.addedAt).toBe("2026-02-01T00:00:00.000Z");
    });

    it("keeps Remove from Watchlist off until a title on the Watchlist is picked", async () => {
      const user = userEvent.setup();
      getListItems.mockImplementation(async (id) => ({
        items: id === "l2" ? [item("tt4", "Detour", { listId: "l2" })] : [],
      }));
      renderShelf();
      await screen.findByText("Detour");
      await user.click(within(library()).getByRole("button", { name: "Select" }));
      await user.click(screen.getByRole("checkbox", { name: "Select Detour" }));

      const toolbar = await screen.findByRole("toolbar", { name: "Selected titles" });
      expect(within(toolbar).getByRole("button", { name: "Remove from Watchlist" })).toBeDisabled();
    });

    it("marks every selected title watched: a film logged, a show's next episode", async () => {
      const user = userEvent.setup();
      getListItems.mockImplementation(async (id) => ({
        items:
          id === "wl"
            ? [item("tt1", "Solaris", { listId: "wl" }), item("tt2", "Mirror", { listId: "wl", type: "series" })]
            : [],
      }));
      markNextEpisodeWatched.mockResolvedValue({ season: 1, episode: 1 } as never);
      const toolbar = await selectBoth(user);

      await user.click(within(toolbar).getByRole("button", { name: "Mark watched" }));

      await waitFor(() => expect(markNextEpisodeWatched).toHaveBeenCalledWith("tt2"));
      expect(logWatch).toHaveBeenCalledWith(expect.objectContaining({ type: "movie", imdbId: "tt1" }));
      expect(await screen.findByText("Marked 2 titles watched")).toBeInTheDocument();
    });

    it("keeps only what couldn't be marked picked, so a retry doesn't take a show's episode after", async () => {
      const user = userEvent.setup();
      getListItems.mockImplementation(async (id) => ({
        items:
          id === "wl"
            ? [
                item("tt1", "Solaris", { listId: "wl", type: "series" }),
                item("tt2", "Mirror", { listId: "wl", type: "series" }),
              ]
            : [],
      }));
      markNextEpisodeWatched.mockReset();
      markNextEpisodeWatched.mockResolvedValue({ season: 1, episode: 1 } as never);
      markNextEpisodeWatched.mockResolvedValueOnce({ season: 1, episode: 1 } as never);
      markNextEpisodeWatched.mockRejectedValueOnce(new ApiError("Something went wrong.", 500));
      const toolbar = await selectBoth(user);

      await user.click(within(toolbar).getByRole("button", { name: "Mark watched" }));
      expect(await within(toolbar).findByText("1 selected")).toBeInTheDocument();
      await waitFor(() => expect(within(toolbar).getByRole("button", { name: "Mark watched" })).toBeEnabled());
      await user.click(within(toolbar).getByRole("button", { name: "Mark watched" }));

      await waitFor(() => expect(markNextEpisodeWatched).toHaveBeenCalledTimes(3));
      const [first, failed, retried] = markNextEpisodeWatched.mock.calls.map(([id]) => id);
      expect(retried).toBe(failed);
      expect(retried).not.toBe(first);
    });

    it("leaves select mode on Escape, clearing the selection", async () => {
      const user = userEvent.setup();
      await selectBoth(user);

      await user.keyboard("{Escape}");

      await waitFor(() => expect(screen.queryByRole("toolbar", { name: "Selected titles" })).toBeNull());
      expect(screen.queryByRole("checkbox")).toBeNull();
      await user.click(within(library()).getByRole("button", { name: "Select" }));
      expect(await screen.findByText("Select titles")).toBeInTheDocument();
    });

    it("drops a selected title a filter hides", async () => {
      const user = userEvent.setup();
      const toolbar = await selectBoth(user);

      await user.type(screen.getByRole("searchbox", { name: "Filter the library by title" }), "Sol");
      await waitFor(() => expect(within(toolbar).getByText("1 selected")).toBeInTheDocument());
      await user.clear(screen.getByRole("searchbox", { name: "Filter the library by title" }));
      expect(within(toolbar).getByText("1 selected")).toBeInTheDocument();
    });
  });
});

describe("ShelfPage pull to refresh", () => {
  it("doesn't bring back a card dismissed while the pull was out", async () => {
    const user = userEvent.setup();
    getPlayback.mockResolvedValue({ playback: [paused()] });
    deletePlayback.mockResolvedValue(undefined as never);
    renderShelf();
    expect((await screen.findAllByText("Understudy")).length).toBeGreaterThan(0);

    // The pull's playback answer is in, from before the dismissal; its lists aren't.
    let landLists = () => {};
    getLists.mockReturnValueOnce(new Promise((done) => (landLists = () => done({ lists: [list("l1", "Renamed")] }))));
    let pulled: Promise<unknown> | void = undefined;
    act(() => {
      pulled = currentRefresh()?.();
    });
    await user.click(first(screen.getAllByRole("button", { name: /remove.*understudy|dismiss.*understudy|understudy.*continue/i }), "the card's dismiss button"));
    await waitFor(() => expect(screen.queryByText("Understudy")).not.toBeInTheDocument());

    await act(async () => {
      landLists();
      await pulled;
    });
    expect(screen.queryByText("Understudy")).not.toBeInTheDocument();
  });
});
