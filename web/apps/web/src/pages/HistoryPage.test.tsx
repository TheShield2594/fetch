import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, useLocation, useNavigate, useNavigationType } from "react-router";
import type { WatchEvent } from "../api";
import { currentRefresh } from "../hooks/usePullToRefresh";
import { ToastProvider } from "../hooks/useToast";
import { readCache, resetDataCacheForTests } from "../utils/dataCache";
import { HistoryPage } from "./HistoryPage";
import { first } from "../test/present";
import { cacheKeys } from "../utils/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getWatchHistory: vi.fn(),
      getWatchHistoryMonths: vi.fn(),
      deleteWatchEvent: vi.fn(),
      deleteWatchEvents: vi.fn(),
      updateWatchEvent: vi.fn(),
      logWatch: vi.fn(),
    },
  };
});

// The panel belongs to the shell and has suites of its own. What this file
// needs from it is the opener, hoisted so a case can assert that a row did —
// or did *not* — open a title.
const openTitle = vi.hoisted(() => vi.fn());
// The page's close handler, so a case can close a panel that wrote.
const titleClose = vi.hoisted(() => ({ current: null as ((event: { wrote: boolean }) => void) | null }));

vi.mock("../components/media-detail/titlePanel", () => ({
  useTitlePanel: () => ({ openTitle, current: null }),
  useOnTitleClose: (handler: (event: { wrote: boolean }) => void) => {
    titleClose.current = handler;
  },
}));

const { api } = await import("../api");
const getWatchHistory = vi.mocked(api.getWatchHistory);
const getWatchHistoryMonths = vi.mocked(api.getWatchHistoryMonths);
const deleteWatchEvent = vi.mocked(api.deleteWatchEvent);
const deleteWatchEvents = vi.mocked(api.deleteWatchEvents);
const logWatch = vi.mocked(api.logWatch);
const updateWatchEvent = vi.mocked(api.updateWatchEvent);

function watched(name: string, over: Partial<WatchEvent> = {}): WatchEvent {
  return {
    id: `ev-${name.toLowerCase()}`,
    imdbId: `tt-${name.toLowerCase()}`,
    type: "movie",
    name,
    watchedAt: new Date().toISOString(),
    dateUnknown: false,
    note: null,
    ...over,
  };
}

const ALIEN = watched("Alien");
const SOLARIS = watched("Solaris", { note: "Rewatch — still holds up" });
const EPISODE = watched("Twin Peaks", { type: "episode", season: 2, episode: 7 });

function BackButton() {
  const navigate = useNavigate();
  return (
    <>
      <button type="button" onClick={() => void navigate(-1)}>browser back</button>
      <button type="button" onClick={() => void navigate(1)}>browser forward</button>
    </>
  );
}

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.search}</output>;
}

// Whether the last navigation pushed or replaced: "did this write add an
// entry to the stack" is the question, and this is its one-word answer.
function NavigationProbe() {
  return <output data-testid="nav-type">{useNavigationType()}</output>;
}

// Where a filter write leaves the history stack's `state`: an open title
// panel keeps its depth there, and a replace navigation that did not hand it
// back would drop it (#1131).
function EntryStateProbe() {
  const { state } = useLocation();
  return (
    <output data-testid="entry-state">
      {state && typeof state === "object" && "title" in state
        ? String((state as { title: unknown }).title)
        : "none"}
    </output>
  );
}

function renderPage(initialEntry = "/history", ...earlier: string[]) {
  return render(
    <MemoryRouter initialEntries={[...earlier, initialEntry]} initialIndex={earlier.length}>
      <ToastProvider>
        <BackButton />
        <LocationProbe />
        <NavigationProbe />
        <HistoryPage />
      </ToastProvider>
    </MemoryRouter>
  );
}

// The cache outlives a mount by design — that is what it is for — so it has to
// be cleared between cases, or one case's history is the next one's first paint.
beforeEach(() => {
  resetDataCacheForTests();
  getWatchHistory.mockResolvedValue([ALIEN, SOLARIS]);
  getWatchHistoryMonths.mockResolvedValue([]);
  openTitle.mockClear();
  // jsdom has no viewport, so the infinite-scroll sentinel never intersects on
  // its own — which is what these cases want: one page, loaded once.
  vi.stubGlobal(
    "IntersectionObserver",
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    }
  );
});

describe("HistoryPage", () => {
  it("reloads its rows after the title panel wrote, and not after it was only looked at", async () => {
    renderPage();
    await screen.findByText("Alien");
    const calls = getWatchHistory.mock.calls.length;
    const monthCalls = getWatchHistoryMonths.mock.calls.length;

    act(() => titleClose.current?.({ wrote: false }));
    expect(getWatchHistory.mock.calls.length).toBe(calls);
    expect(getWatchHistoryMonths.mock.calls.length).toBe(monthCalls);

    // The watch of Alien was deleted in the panel.
    getWatchHistory.mockResolvedValue([SOLARIS]);
    act(() => titleClose.current?.({ wrote: true }));

    await waitFor(() => expect(screen.queryByText("Alien")).not.toBeInTheDocument());
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    // From the top: offsets counted from the stale rows mean nothing now.
    expect(getWatchHistory).toHaveBeenLastCalledWith(25, 0, expect.anything());
    // The month menu too: a backdated watch can open a month it lacks.
    expect(getWatchHistoryMonths.mock.calls.length).toBe(monthCalls + 1);
  });

  it("keeps the cached rows on screen while a revisit asks again (#1088)", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      const first = renderPage();
      await screen.findByText("Alien");
      first.unmount();

      // A minute on: no longer fresh, so asked again, and the answer is slow.
      vi.setSystemTime(Date.now() + 60_000);
      let answer: (page: WatchEvent[]) => void = () => {};
      getWatchHistory.mockImplementation(() => new Promise((resolve) => (answer = resolve)));
      renderPage();
      expect(screen.getByText("Alien")).toBeInTheDocument();
      expect(screen.getByText("Solaris")).toBeInTheDocument();

      await act(async () => answer([SOLARIS]));
      await waitFor(() => expect(screen.queryByText("Alien")).not.toBeInTheDocument());
      expect(screen.getByText("Solaris")).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it("asks the server for the filtered type rather than filtering the loaded page", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Episodes" }));

    await waitFor(() =>
      expect(getWatchHistory).toHaveBeenLastCalledWith(25, 0, {
        type: "episode",
        signal: expect.any(AbortSignal),
      })
    );
  });

  it("keeps the filter pills reachable when the fetch fails", async () => {
    getWatchHistory.mockRejectedValue(new Error("Network down"));
    renderPage();

    expect(await screen.findByText("Network down")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Films" })).toBeInTheDocument();
  });

  // A button inside a button has no defined accessible mapping, and assistive
  // tech resolves it differently from one implementation to the next — the row
  // was a role="button" wrapping the note and delete controls. All three are
  // still here; none of them contains another.
  it("keeps the row's three controls as siblings, not nested buttons", async () => {
    renderPage();
    await screen.findByText("Alien");

    const open = screen.getByRole("button", { name: /open details for alien/i });
    const note = screen.getByRole("button", { name: /add note to alien/i });
    const remove = screen.getByRole("button", { name: /delete watch of alien/i });

    const pairs: [HTMLElement, HTMLElement][] = [[open, note], [open, remove], [note, remove]];
    for (const [a, b] of pairs) {
      expect(a.contains(b)).toBe(false);
      expect(b.contains(a)).toBe(false);
    }
  });

  it("removes a row optimistically and offers the way back", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    renderPage();
    await screen.findByText("Alien");

    await user.click(first(screen.getAllByRole("button", { name: /delete watch of alien/i }), "delete button"));

    await waitFor(() => expect(screen.queryByText("Alien")).not.toBeInTheDocument());
    expect(await screen.findByText(/Removed Alien from history/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /undo/i })).toBeInTheDocument();
  });

  // The row's controls used to sit inside a role="button" that swallowed Enter
  // and Space, so a keystroke bubbling up from one of them was cancelled there
  // and the detail panel opened where a keyboard user had asked to delete. The
  // row-opening control is a sibling of these two now, not their ancestor —
  // which is also what stops the pair reading as a button inside a button.
  it("deletes from the keyboard rather than opening the panel", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    renderPage();
    await screen.findByText("Alien");

    first(screen.getAllByRole("button", { name: /delete watch of alien/i }), "delete button").focus();
    await user.keyboard("{Enter}");

    await waitFor(() => expect(deleteWatchEvent).toHaveBeenCalledWith(ALIEN.id));
    expect(openTitle).not.toHaveBeenCalled();
  });

  it("opens the note editor from the keyboard, on Space as well", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    screen.getByRole("button", { name: /add note to alien/i }).focus();
    await user.keyboard(" ");

    expect(await screen.findByLabelText(/^note on alien$/i)).toBeInTheDocument();
    expect(openTitle).not.toHaveBeenCalled();
  });

  it("puts a row back when the delete fails", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockRejectedValue(new Error("Server said no"));
    renderPage();
    await screen.findByText("Alien");

    await user.click(first(screen.getAllByRole("button", { name: /delete watch of alien/i }), "delete button"));

    expect(await screen.findByText("Server said no")).toBeInTheDocument();
    expect(screen.getByText("Alien")).toBeInTheDocument();
  });

  // The bulk picker (#1132): one request for the lot, the way back for every
  // row, and a door that closes from either side.
  it("removes the picked rows with one request and offers the way back", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockResolvedValue([ALIEN, SOLARIS, EPISODE]);
    deleteWatchEvents.mockResolvedValue({ deleted: 3 } as never);
    // The undo re-logs each row in the order they were picked, and the row
    // the server hands back is the row restored.
    const removed = [ALIEN, SOLARIS, EPISODE];
    logWatch.mockImplementation(async () => ({ watchEvent: removed.shift()! }) as never);
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: /select alien/i }));
    await user.click(screen.getByRole("checkbox", { name: /select solaris/i }));
    await user.click(screen.getByRole("checkbox", { name: /select twin peaks/i }));
    await user.click(screen.getByRole("button", { name: /^Delete$/ }));

    await waitFor(() => expect(screen.queryByText("Alien")).not.toBeInTheDocument());
    expect(screen.queryByText("Solaris")).not.toBeInTheDocument();
    expect(screen.queryByText("Twin Peaks")).not.toBeInTheDocument();
    // One request carried all three; no row-by-row deletes behind it.
    expect(deleteWatchEvents).toHaveBeenCalledTimes(1);
    expect(deleteWatchEvents).toHaveBeenCalledWith(["ev-alien", "ev-solaris", "ev-twin peaks"]);
    expect(deleteWatchEvent).not.toHaveBeenCalled();

    expect(await screen.findByText("Removed 3 watches")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /undo/i }));

    // Back where they were, with the dates they had.
    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    expect(screen.getByText("Twin Peaks")).toBeInTheDocument();
    expect(logWatch).toHaveBeenCalledTimes(3);
  });

  it("puts the picked rows back when the bulk remove fails", async () => {
    const user = userEvent.setup();
    deleteWatchEvents.mockRejectedValue(new Error("Server said no"));
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: /select alien/i }));
    await user.click(screen.getByRole("checkbox", { name: /select solaris/i }));
    await user.click(screen.getByRole("button", { name: /^Delete$/ }));

    expect(await screen.findByText("Server said no")).toBeInTheDocument();
    expect(screen.getByText("Alien")).toBeInTheDocument();
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    expect(deleteWatchEvents).toHaveBeenCalledTimes(1);
  });

  it("picks every loaded row at once, and drops the picks the same way", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("button", { name: "Select all loaded" }));

    expect(await screen.findByText("2 selected")).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: /select alien/i })).toBeChecked();
    expect(screen.getByRole("checkbox", { name: /select solaris/i })).toBeChecked();

    await user.click(screen.getByRole("button", { name: "Deselect all" }));
    expect(screen.getByText("Select watches")).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: /select alien/i })).not.toBeChecked();
  });

  it("leaves select mode on Esc, or with Cancel, without removing anything", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Select" }));
    expect(screen.getByRole("checkbox", { name: /select alien/i })).toBeInTheDocument();
    await user.click(screen.getByRole("checkbox", { name: /select alien/i }));
    expect(await screen.findByText("1 selected")).toBeInTheDocument();

    await user.keyboard("{Escape}");
    expect(screen.queryByRole("checkbox", { name: /select alien/i })).not.toBeInTheDocument();
    expect(deleteWatchEvents).not.toHaveBeenCalled();

    // And by the button, after picking again.
    await user.click(screen.getByRole("button", { name: "Select" }));
    await user.click(screen.getByRole("checkbox", { name: /select alien/i }));
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("checkbox", { name: /select alien/i })).not.toBeInTheDocument();
    expect(deleteWatchEvents).not.toHaveBeenCalled();
  });
});

describe("HistoryPage group headings", () => {
  it("re-labels an overnight tab instead of leaving yesterday's watches under Today", async () => {
    vi.useFakeTimers();
    try {
      vi.setSystemTime(new Date(2026, 4, 15, 23, 50));
      getWatchHistory.mockResolvedValue([
        watched("Alien", { watchedAt: new Date(2026, 4, 15, 20, 0).toISOString() }),
      ]);

      renderPage();
      // The fetch resolves on a microtask, which fake timers do not hold up.
      await act(async () => {});
      expect(screen.getByText("Today")).toBeInTheDocument();

      // Past midnight, without the tab being touched.
      await act(async () => {
        vi.advanceTimersByTime(11 * 60 * 1000);
      });

      expect(screen.getByText("Yesterday")).toBeInTheDocument();
      expect(screen.queryByText("Today")).not.toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });
});

describe("HistoryPage caching and pagination", () => {
  const byFilter = async (
    _limit: number,
    _offset: number,
    opts?: { type?: "movie" | "episode" }
  ) => (opts?.type === "movie" ? [ALIEN] : [ALIEN, EPISODE]);

  /**
   * Replaces the inert observer from `beforeEach` with one the case drives:
   * jsdom lays nothing out, so the sentinel never intersects on its own.
   * Returns the trigger, which always fires the newest observer — the effect
   * builds a fresh one each time the list it is watching changes.
   */
  /*
   * Stubs IntersectionObserver and hands back a trigger for the scroll sentinel.
   *
   * The trigger waits for the page to have constructed its observer, and that
   * wait is the whole point. `fire` is assigned from the constructor, and the
   * page only constructs an observer from an effect that runs once the first
   * page has landed and reported more to come — which is a later commit than
   * the one `findByText` resolves on. Firing before it is a lost edge: the call
   * reaches the placeholder, nothing retries it, and the `waitFor` that follows
   * then polls an assertion that can never come true. It fails as a timeout, so
   * it reads like slowness and is not — a longer timeout would not have helped.
   *
   * That was an intermittent failure of the in-flight-page test below, which
   * only showed under full-suite load and never in the file on its own.
   */
  function observeScrollSentinel() {
    let fire: (() => void) | null = null;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
          fire = () => callback([{ isIntersecting: true }]);
        }
        observe() {}
        unobserve() {}
        disconnect() {}
      }
    );
    return async () => {
      await waitFor(() => expect(fire).not.toBeNull());
      await act(async () => {
        fire!();
      });
    };
  }

  // An episode row writes its title and its S2E7 in separate elements, so the
  // row's accessible name is what names one whole row.
  const findEpisode = () => screen.findByRole("button", { name: "Open details for Twin Peaks S2E7" });
  const episodeRow = () => screen.queryByRole("button", { name: "Open details for Twin Peaks S2E7" });

  /*
   * The cache key has to carry the filter, because the filter is half the
   * question the server answered. Keyed on a constant, a movies-only page was
   * stored as though it were the whole history — and the next mount, which
   * starts at "All", read it back and painted it as complete.
   *
   * Asserted against the cache rather than the screen: what goes wrong is what
   * gets written, and the page it poisons is the next mount, not this one.
   */
  it("stores a filtered page under a key of its own", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockImplementation(byFilter as never);
    renderPage();
    await findEpisode();

    await user.click(screen.getByRole("button", { name: "Films" }));
    await waitFor(() => expect(episodeRow()).not.toBeInTheDocument());

    expect(readCache(cacheKeys.historyEvents("movie"))).toEqual([ALIEN]);
    // Untouched: still the whole history, which is what the next mount opens on.
    expect(readCache(cacheKeys.historyEvents("all"))).toEqual([ALIEN, EPISODE]);
  });

  /*
   * Infinite scroll fires near the bottom; the user taps a filter before the
   * page lands. Appending it would put a page of the old result set under the
   * new one's heading — and leave the next page starting from the wrong row.
   */
  it("drops an in-flight page when the filter changes under it", async () => {
    const user = userEvent.setup();
    const intersect = observeScrollSentinel();

    // A full page, so the list reports more to come and the sentinel is live.
    const firstPage = Array.from({ length: 25 }, (_, i) => watched(`Feature ${i}`));
    let releaseSecondPage: () => void = () => {};
    const secondPage = new Promise<WatchEvent[]>((r) => {
      releaseSecondPage = () => r([watched("Late Arrival")]);
    });
    getWatchHistory.mockImplementation((async (
      _limit: number,
      offset: number,
      opts?: { type?: "movie" | "episode" }
    ) => {
      if (opts?.type === "episode") return [EPISODE];
      return offset === 0 ? firstPage : secondPage;
    }) as never);
    renderPage();
    // The last row of the first page, not the first: the sentinel is only
    // observed once the whole page has committed and reported more to come, so
    // waiting for row 0 would leave the fire below racing the commit that makes
    // it land somewhere.
    await screen.findByText("Feature 24");

    await intersect();
    // `toHaveBeenCalledWith`, not `toHaveBeenLastCalledWith`: what this test is
    // about is a filter change dropping the page that was in flight, and the
    // precondition for that is only ever "the offset-25 page was asked for".
    // Pinning it as the *last* call asks a question the test does not mean —
    // and one whose answer another render can change — so it failed
    // intermittently under full-suite load while the behaviour was fine.
    await waitFor(() => expect(getWatchHistory).toHaveBeenCalledWith(25, 25, expect.anything()));
    await user.click(screen.getByRole("button", { name: "Episodes" }));
    await findEpisode();

    await act(async () => {
      releaseSecondPage();
    });

    expect(screen.queryByText("Late Arrival")).not.toBeInTheDocument();
    expect(screen.queryByText("Feature 0")).not.toBeInTheDocument();
  });

  /*
   * A delete removes the row here and on the server at once, so every offset
   * past it moves — including the one a page already in flight was asking for.
   * Tracking the offset separately and nudging it by ±1 compensated for the
   * shift *next* time and left the page in flight reading the old numbering, so
   * the row that moved into its place was never fetched by anyone.
   *
   * The history the server holds is modelled here, because that skipped row is
   * the whole defect and a fixed mock response cannot show it.
   */
  it("skips no row when a delete lands while a page is in flight", async () => {
    const user = userEvent.setup();
    const intersect = observeScrollSentinel();

    const server = Array.from({ length: 40 }, (_, i) => watched(`Feature ${i}`));
    let releasePage: () => void = () => {};
    let pending: Promise<WatchEvent[]> | null = null;
    getWatchHistory.mockImplementation((async (limit: number, offset: number) => {
      if (offset === 0) return server.slice(0, limit);
      // Held open, and answered from the list as it stands when it is released —
      // a read the server runs after the delete has already gone through.
      pending = new Promise<WatchEvent[]>((r) => {
        releasePage = () => r(server.slice(offset, offset + limit));
      });
      return pending;
    }) as never);
    deleteWatchEvent.mockImplementation((async (id: string) => {
      server.splice(server.findIndex((e) => e.id === id), 1);
    }) as never);
    renderPage();
    // Row 24, for the same reason as the test above: the sentinel is not
    // observed until the whole first page has committed.
    await screen.findByText("Feature 24");

    await intersect();
    await user.click(first(screen.getAllByRole("button", { name: /delete watch of feature 0/i }), "delete button"));
    await waitFor(() => expect(screen.queryByText("Feature 0")).not.toBeInTheDocument());
    await act(async () => {
      releasePage();
    });
    // The scroll sentinel is still at the bottom of a list that is one row
    // shorter than it was, so the page it asks for next is the one that counts.
    await intersect();
    await act(async () => {
      releasePage();
    });
    await screen.findByText("Feature 25");

    // Feature 24 was the last row of the first page; 25 is the one the stale
    // offset used to jump over, since deleting Feature 0 moved it into 24's place.
    for (const name of ["Feature 24", "Feature 25", "Feature 26"]) {
      expect(screen.getAllByText(name)).toHaveLength(1);
    }
  });

  /*
   * A delete shortens the cached first page here (24 of 25). Reused on a return
   * within the fresh window, its row count said "last page" and nothing older
   * could be reached; whether more exist is the server's answer, kept beside it.
   */
  it("still offers older events on a return after a delete shortened the cached page", async () => {
    const user = userEvent.setup();
    const server = Array.from({ length: 40 }, (_, i) => watched(`Feature ${i}`));
    getWatchHistory.mockImplementation((async (limit: number, offset: number) =>
      server.slice(offset, offset + limit)) as never);
    deleteWatchEvent.mockImplementation((async (id: string) => {
      server.splice(server.findIndex((e) => e.id === id), 1);
    }) as never);
    const firstVisit = renderPage();
    await screen.findByText("Feature 24");
    await user.click(first(screen.getAllByRole("button", { name: /delete watch of feature 0/i }), "delete button"));
    await waitFor(() => expect(screen.queryByText("Feature 0")).not.toBeInTheDocument());
    firstVisit.unmount();
    getWatchHistory.mockClear();

    // Stricter than `observeScrollSentinel`: a disconnected observer can't
    // fire. The sentinel's first commit still has the initial `hasMore`, so
    // only one that survives the reuse below shows the page reporting more.
    let live: (() => void) | null = null;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        private readonly fire: () => void;
        constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
          this.fire = () => callback([{ isIntersecting: true }]);
        }
        observe() {
          live = this.fire;
        }
        unobserve() {}
        disconnect() {
          if (live === this.fire) live = null;
        }
      }
    );
    renderPage();
    await screen.findByText("Feature 24");
    // The fresh first page is reused rather than asked for again…
    expect(getWatchHistory).not.toHaveBeenCalledWith(25, 0, expect.anything());
    // …and the list still reports more, from where the shortened page ends.
    await waitFor(() => expect(live).not.toBeNull());
    await act(async () => {
      live!();
    });
    await waitFor(() => expect(getWatchHistory).toHaveBeenCalledWith(25, 24, expect.anything()));
    await screen.findByText("Feature 25");
  });
});

describe("HistoryPage, loading more while a delete is in flight", () => {
  /*
   * The row leaves the screen at once but the server's list keeps it until the
   * delete lands. A page asked for in between started a row early (repeating
   * one), and the page after it, once the delete landed, skipped one.
   */
  it("waits for the delete, then pages on with nothing repeated or skipped", async () => {
    const user = userEvent.setup();
    const server = Array.from({ length: 80 }, (_, i) => watched(`Feature ${i}`));
    getWatchHistory.mockImplementation((async (limit: number, offset: number) =>
      server.slice(offset, offset + limit)) as never);
    let settleDelete: () => void = () => {};
    deleteWatchEvent.mockImplementation(((id: string) =>
      new Promise<void>((resolve) => {
        settleDelete = () => {
          server.splice(server.findIndex((e) => e.id === id), 1);
          resolve();
        };
      })) as never);
    let live: (() => void) | null = null;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        private readonly fire: () => void;
        constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
          this.fire = () => callback([{ isIntersecting: true }]);
        }
        observe() {
          live = this.fire;
        }
        unobserve() {}
        disconnect() {
          if (live === this.fire) live = null;
        }
      }
    );
    renderPage();
    await screen.findByText("Feature 24");

    await user.click(first(screen.getAllByRole("button", { name: /delete watch of feature 3/i }), "delete button"));
    await waitFor(() => expect(screen.queryByText("Feature 3")).not.toBeInTheDocument());
    // The sentinel comes into view before the server has answered the delete.
    getWatchHistory.mockClear();
    await act(async () => {
      live?.();
    });
    expect(getWatchHistory).not.toHaveBeenCalled();

    await act(async () => {
      settleDelete();
    });
    // Settled: the sentinel is armed again and the next page starts where the
    // server's list now has the 25th row.
    await waitFor(() => expect(live).not.toBeNull());
    await act(async () => {
      live!();
    });
    await screen.findByText("Feature 49");
    expect(getWatchHistory).toHaveBeenCalledWith(25, 24, expect.anything());
    expect(screen.getAllByText("Feature 24")).toHaveLength(1);
    expect(screen.getByText("Feature 25")).toBeInTheDocument();
  });
  it("stops paging while the next page keeps failing, and asks again only from Retry", async () => {
    const user = userEvent.setup();
    const server = Array.from({ length: 40 }, (_, i) => watched(`Feature ${i}`));
    getWatchHistory.mockImplementation((async (limit: number, offset: number) => {
      if (offset > 0) throw new Error("Too many requests");
      return server.slice(offset, offset + limit);
    }) as never);
    let live: (() => void) | null = null;
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        private readonly fire: () => void;
        constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
          this.fire = () => callback([{ isIntersecting: true }]);
        }
        observe() {
          live = this.fire;
        }
        unobserve() {}
        disconnect() {
          if (live === this.fire) live = null;
        }
      }
    );
    renderPage();
    await screen.findByText("Feature 24");
    await waitFor(() => expect(live).not.toBeNull());

    await act(async () => {
      live!();
    });
    await screen.findByText("Too many requests");
    // The failure must not re-arm the sentinel, which is still on screen.
    expect(live).toBeNull();
    expect(getWatchHistory.mock.calls.filter((c) => c[1] === 25)).toHaveLength(1);

    getWatchHistory.mockImplementation((async (limit: number, offset: number) =>
      server.slice(offset, offset + limit)) as never);
    await user.click(screen.getByRole("button", { name: "Retry" }));
    await screen.findByText("Feature 39");
  });
});

describe("HistoryPage notes", () => {
  it("shows a note that came with the event", async () => {
    renderPage();

    expect(await screen.findByText("Rewatch — still holds up")).toBeInTheDocument();
  });

  it("adds a note to a watch that had none", async () => {
    const user = userEvent.setup();
    updateWatchEvent.mockResolvedValue({ watchEvent: watched("Alien", { note: "Saw it at the BFI" }) });
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /add note to alien/i }));
    await user.type(screen.getByLabelText(/^note on alien$/i), "Saw it at the BFI");
    await user.click(screen.getByRole("button", { name: /save note/i }));

    expect(await screen.findByText("Saw it at the BFI")).toBeInTheDocument();
    expect(updateWatchEvent).toHaveBeenCalledWith(ALIEN.id, { note: "Saw it at the BFI" });
    expect(screen.queryByRole("button", { name: /save note/i })).not.toBeInTheDocument();
  });

  it("clears a note when the field is emptied, rather than saving a blank one", async () => {
    const user = userEvent.setup();
    updateWatchEvent.mockResolvedValue({ watchEvent: watched("Solaris", { note: null }) });
    renderPage();
    await screen.findByText("Rewatch — still holds up");

    await user.click(screen.getByRole("button", { name: /edit note on solaris/i }));
    await user.clear(screen.getByLabelText(/^note on solaris$/i));
    await user.click(screen.getByRole("button", { name: /save note/i }));

    expect(updateWatchEvent).toHaveBeenCalledWith(SOLARIS.id, { note: null });
    await waitFor(() =>
      expect(screen.queryByText("Rewatch — still holds up")).not.toBeInTheDocument()
    );
  });

  // A failed save that closed the editor would cost the user everything they
  // typed, and the row would go on showing the old note as if nothing happened.
  it("keeps the draft open when the save fails", async () => {
    const user = userEvent.setup();
    updateWatchEvent.mockRejectedValue(new Error("Save failed"));
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /add note to alien/i }));
    await user.type(screen.getByLabelText(/^note on alien$/i), "Half-written thought");
    await user.click(screen.getByRole("button", { name: /save note/i }));

    expect(await screen.findByText("Save failed")).toBeInTheDocument();
    expect(screen.getByLabelText(/^note on alien$/i)).toHaveValue("Half-written thought");
  });

  it("doesn't call the server when nothing changed", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Rewatch — still holds up");

    await user.click(screen.getByRole("button", { name: /edit note on solaris/i }));
    await user.click(screen.getByRole("button", { name: /save note/i }));

    expect(updateWatchEvent).not.toHaveBeenCalled();
    expect(screen.getByText("Rewatch — still holds up")).toBeInTheDocument();
  });

  it("discards the draft on Escape", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /add note to alien/i }));
    await user.type(screen.getByLabelText(/^note on alien$/i), "Never mind{Escape}");

    expect(screen.queryByLabelText(/^note on alien$/i)).not.toBeInTheDocument();
    expect(updateWatchEvent).not.toHaveBeenCalled();
  });
});

describe("HistoryPage rewatches (#1306)", () => {
  it("marks the plays the API flags as rewatches, and only those", async () => {
    getWatchHistory.mockResolvedValue([
      watched("Alien", { rewatch: true }),
      watched("Solaris", { rewatch: false }),
      watched("Heat"),
    ]);
    renderPage();
    await screen.findByText("Heat");

    expect(screen.getAllByText("Rewatch")).toHaveLength(1);
    const alienRow = screen.getByRole("button", { name: /open details for alien/i }).parentElement!;
    expect(alienRow).toHaveTextContent("Rewatch");
  });
});

describe("HistoryPage Edit date (#1303)", () => {
  it("moves a watch to the date entered and shows it straight away", async () => {
    const user = userEvent.setup();
    const when = new Date(2025, 11, 24, 21, 30);
    updateWatchEvent.mockResolvedValue({ watchEvent: { ...ALIEN, watchedAt: when.toISOString(), dateUnknown: false } });
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /edit date of alien/i }));
    fireEvent.change(screen.getByLabelText(/when you watched alien/i), { target: { value: "2025-12-24T21:30" } });
    await user.click(screen.getByRole("button", { name: /save date/i }));

    expect(updateWatchEvent).toHaveBeenCalledWith(ALIEN.id, { watchedAt: when.toISOString(), dateUnknown: false });
    await waitFor(() => expect(screen.queryByRole("button", { name: /save date/i })).not.toBeInTheDocument());
    // The row now carries the new date: its time, under the day it moved to.
    const time = when.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" });
    expect(document.querySelector(`time[datetime="${when.toISOString()}"]`)).toHaveTextContent(time);
    expect(await screen.findByText("Date changed")).toBeInTheDocument();
  });

  it("closes on Escape without saving", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /edit date of alien/i }));
    await user.keyboard("{Escape}");

    expect(screen.queryByLabelText(/when you watched alien/i)).not.toBeInTheDocument();
    expect(updateWatchEvent).not.toHaveBeenCalled();
  });

  it("marks a date unknown, and keeps the form when the save fails", async () => {
    const user = userEvent.setup();
    updateWatchEvent.mockRejectedValueOnce(new Error("Server said no"));
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /edit date of alien/i }));
    await user.click(screen.getByRole("checkbox", { name: "Date unknown" }));
    await user.click(screen.getByRole("button", { name: /save date/i }));

    expect(updateWatchEvent).toHaveBeenCalledWith(ALIEN.id, { dateUnknown: true });
    expect(await screen.findByText("Server said no")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /save date/i })).toBeInTheDocument();
  });
});

describe("HistoryPage on a phone", () => {
  // One button per row and a sheet, where three buttons cut the titles short.
  beforeEach(() =>
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: query === "(max-width: 639px)",
      media: query,
      addEventListener() {},
      removeEventListener() {},
    }))
  );
  afterEach(() => vi.unstubAllGlobals());

  it("opens a row's actions in a sheet and runs the one chosen once it has closed", async () => {
    const user = userEvent.setup();
    renderPage();
    await user.click(await screen.findByRole("button", { name: "More for Alien" }));
    expect(screen.queryByRole("button", { name: /edit date of alien/i })).not.toBeInTheDocument();

    const sheet = screen.getByRole("dialog", { name: "Alien" });
    await user.click(within(sheet).getByRole("button", { name: "Add note" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    await waitFor(() => expect(screen.getByRole("textbox", { name: /note/i })).toHaveFocus());
  });

  it("closes on Escape having done nothing", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockClear();
    renderPage();
    const more = await screen.findByRole("button", { name: "More for Solaris" });
    await user.click(more);
    expect(screen.getByRole("button", { name: "Edit note" })).toBeInTheDocument();
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument());
    expect(more).toHaveFocus();
    expect(deleteWatchEvent).not.toHaveBeenCalled();
  });
});

describe("HistoryPage binges, days and finding things", () => {
  const svu = (episode: number, hour: number, over: Partial<WatchEvent> = {}) =>
    watched("Law & Order: SVU", {
      id: `ev-svu-${episode}`,
      imdbId: `tt-svu-2-${episode}`,
      seriesImdbId: "tt-svu",
      type: "episode",
      season: 2,
      episode,
      runtime: 42,
      watchedAt: new Date(2026, 4, 12, hour, 5).toISOString(),
      ...over,
    });
  const BINGE = [18, 17, 16, 15, 14, 13].map((episode, i) => svu(episode, 23 - i));

  // The issue's first "done when".
  it("puts six consecutive episodes of one show on one row", async () => {
    getWatchHistory.mockResolvedValue(BINGE);
    renderPage();

    expect(await screen.findByText("S2 E13–E18 · 6 episodes")).toBeInTheDocument();
    expect(screen.getAllByText("Law & Order: SVU")).toHaveLength(1);
    expect(screen.getAllByRole("button", { name: /open details for/i })).toHaveLength(1);
    // The per-watch controls are a click away, not gone.
    expect(screen.queryByRole("button", { name: /delete watch of/i })).toBeNull();
  });

  it("opens the run to its episodes, each with its own note and delete", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockResolvedValue(BINGE);
    renderPage();

    const toggle = await screen.findByRole("button", { name: "Show the 6 episodes of Law & Order: SVU" });
    expect(toggle).toHaveAttribute("aria-expanded", "false");
    await user.click(toggle);

    expect(screen.getByRole("button", { name: "Hide the 6 episodes of Law & Order: SVU" })).toHaveAttribute(
      "aria-expanded",
      "true"
    );
    expect(screen.getAllByRole("button", { name: /delete watch of law & order: svu s2e\d+/i })).toHaveLength(6);
    expect(screen.getByRole("button", { name: "Add note to Law & Order: SVU S2E13" })).toBeInTheDocument();
  });

  it("opens the show from the collapsed row, at the run's latest episode", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockResolvedValue(BINGE);
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Open details for Law & Order: SVU" }));

    expect(openTitle).toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt-svu", type: "series" }), {
      episode: "2x18",
    });
  });

  // #1304: at the episode, not at the top of the show.
  it("opens an episode row at that episode, and a film as before", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockResolvedValue([
      svu(5, 22),
      watched("Alien", { watchedAt: new Date(2026, 4, 11, 20, 0).toISOString() }),
    ]);
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Open details for Law & Order: SVU S2E5" }));
    expect(openTitle).toHaveBeenLastCalledWith(expect.objectContaining({ imdbId: "tt-svu", type: "series" }), {
      episode: "2x5",
    });

    await user.click(screen.getByRole("button", { name: "Open details for Alien" }));
    expect(openTitle).toHaveBeenLastCalledWith(expect.objectContaining({ imdbId: "tt-alien", type: "movie" }), undefined);
  });

  it("shrinks the run when one of its episodes is deleted", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    getWatchHistory.mockResolvedValue(BINGE);
    renderPage();

    await user.click(await screen.findByRole("button", { name: /show the 6 episodes/i }));
    await user.click(screen.getByRole("button", { name: "Delete watch of Law & Order: SVU S2E18" }));

    expect(await screen.findByText("S2 E13–E17 · 5 episodes")).toBeInTheDocument();
  });

  it("opens two sittings of one show in a day separately", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockResolvedValue([
      svu(18, 23),
      svu(17, 22),
      watched("Alien", { watchedAt: new Date(2026, 4, 12, 20, 0).toISOString() }),
      svu(16, 18),
      svu(15, 17),
    ]);
    renderPage();

    const toggles = await screen.findAllByRole("button", { name: "Show the 2 episodes of Law & Order: SVU" });
    expect(toggles).toHaveLength(2);
    expect(toggles[0]!.getAttribute("aria-controls")).not.toBe(toggles[1]!.getAttribute("aria-controls"));
    await user.click(toggles[0]!);

    expect(screen.getAllByRole("button", { name: /delete watch of law & order: svu/i })).toHaveLength(2);
  });

  it("heads each day with what it added up to", async () => {
    getWatchHistory.mockResolvedValue([
      ...BINGE.slice(0, 3),
      watched("Alien", { runtime: 117, watchedAt: new Date(2026, 4, 12, 14, 0).toISOString() }),
    ]);
    renderPage();

    // 3 × 42 + 117 minutes.
    expect(await screen.findByText("3 episodes, 1 film · 4h 3m")).toBeInTheDocument();
  });

  it("shows the profile's own rating on a row", async () => {
    getWatchHistory.mockResolvedValue([watched("Alien", { rating: 9 })]);
    renderPage();

    expect(await screen.findByRole("img", { name: "Your rating: 4.5 out of 5" })).toBeInTheDocument();
  });

  it("sends a title filter to the server once typing pauses, and keeps it in the URL", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.type(screen.getByRole("searchbox", { name: "Filter history by title" }), "law");

    await waitFor(() =>
      expect(getWatchHistory).toHaveBeenLastCalledWith(25, 0, expect.objectContaining({ q: "law" }))
    );
    // One request for the finished word, not one per letter.
    expect(getWatchHistory.mock.calls.filter(([, , opts]) => opts?.q).map(([, , opts]) => opts?.q)).toEqual(["law"]);
  });

  it("follows Back to an earlier search instead of writing the newer one over it", async () => {
    const user = userEvent.setup();
    renderPage("/history?q=law", "/history?q=alien");
    const field = screen.getByRole("searchbox", { name: "Filter history by title" });
    expect(field).toHaveValue("law");

    await user.click(screen.getByRole("button", { name: "browser back" }));

    await waitFor(() => expect(field).toHaveValue("alien"));
    // Past the debounce: the restored search is still the one being asked for.
    await new Promise((resolve) => setTimeout(resolve, 450));
    expect(field).toHaveValue("alien");
    expect(getWatchHistory).toHaveBeenLastCalledWith(25, 0, expect.objectContaining({ q: "alien" }));
  });

  it("follows Back and then Forward between two searches", async () => {
    const user = userEvent.setup();
    renderPage("/history?q=law", "/history?q=alien");
    const field = screen.getByRole("searchbox", { name: "Filter history by title" });

    await user.click(screen.getByRole("button", { name: "browser back" }));
    await waitFor(() => expect(field).toHaveValue("alien"));
    await user.click(screen.getByRole("button", { name: "browser forward" }));
    await waitFor(() => expect(field).toHaveValue("law"));

    await new Promise((resolve) => setTimeout(resolve, 450));
    expect(field).toHaveValue("law");
    expect(getWatchHistory).toHaveBeenLastCalledWith(25, 0, expect.objectContaining({ q: "law" }));
  });

  it("says so when the filter matches nothing, and offers the way back", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockImplementation(async (_limit, _offset, opts) => (opts?.q ? [] : [ALIEN]));
    renderPage("/history?q=zzz");

    expect(await screen.findByText("Nothing in your history matches “zzz”.")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Show all history" }));

    expect(await screen.findByText("Alien")).toBeInTheDocument();
  });

  // The issue's second "done when": a month, without scrolling to it.
  it("jumps to a month by asking for everything before its end", async () => {
    const user = userEvent.setup();
    getWatchHistoryMonths.mockResolvedValue([
      { month: "2026-05", events: 12 },
      { month: "2025-03", events: 142 },
    ]);
    renderPage();
    await screen.findByText("Alien");

    await user.selectOptions(await screen.findByRole("combobox", { name: "Jump to a month" }), "2025-03");

    await waitFor(() =>
      expect(getWatchHistory).toHaveBeenLastCalledWith(
        25,
        0,
        expect.objectContaining({ before: new Date(2025, 3, 1).toISOString() })
      )
    );
    expect(screen.getByText(/From the end of March 2025/)).toBeInTheDocument();

    // Back to the latest watches, which were read moments ago: shown from the
    // cache rather than asked for again (#976).
    const callsBefore = getWatchHistory.mock.calls.length;
    await user.click(screen.getByRole("button", { name: "Back to latest" }));
    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.queryByText(/From the end of March 2025/)).toBeNull();
    expect(getWatchHistory).toHaveBeenCalledTimes(callsBefore);
  });

  it("opens at the month a link names — which is how Stats gets here", async () => {
    renderPage("/history?month=2025-03");

    await waitFor(() =>
      expect(getWatchHistory).toHaveBeenCalledWith(
        25,
        0,
        expect.objectContaining({ before: new Date(2025, 3, 1).toISOString() })
      )
    );
  });

  it("narrows to a genre a Stats link names, and lets it go (#1102)", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockImplementation(async (_limit, _offset, opts) => (opts?.genre === "Drama" ? [SOLARIS] : [ALIEN, SOLARIS]));
    renderPage("/history?genre=Drama");

    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    expect(getWatchHistory).toHaveBeenCalledWith(25, 0, expect.objectContaining({ genre: "Drama" }));
    expect(screen.queryByText("Alien")).toBeNull();
    expect(screen.getByText("Only Drama.")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Every genre" }));

    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.queryByText("Only Drama.")).toBeNull();
  });

  it("says so when a genre has nothing watched", async () => {
    getWatchHistory.mockImplementation(async (_limit, _offset, opts) => (opts?.genre ? [] : [ALIEN]));
    renderPage("/history?genre=Western");

    expect(await screen.findByText("Nothing in Western watched yet.")).toBeInTheDocument();
  });

  it("shows none of the previous list's rows when the next one fails to load", async () => {
    const user = userEvent.setup();
    getWatchHistory.mockImplementation(async (_limit, _offset, opts) => {
      if (opts?.type === "movie") throw new Error("Network down");
      return [ALIEN, SOLARIS];
    });
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Films" }));

    expect(await screen.findByText("Network down")).toBeInTheDocument();
    expect(screen.queryByText("Alien")).toBeNull();
  });

  it("does not file a filtered list in the cache as the history", async () => {
    getWatchHistory.mockResolvedValue([ALIEN]);
    renderPage("/history?q=alien");
    await screen.findByText("Alien");

    expect(readCache(cacheKeys.historyEvents("all"))).toBeUndefined();
  });

  // The kind is part of the address (#1131): the page opens on the one the URL
  // names, writes changes there, and — like `q`, `genre` and the month — moves
  // within the page instead of piling entries onto the stack.
  it("opens on the kind the URL names, and asks the server for it", async () => {
    renderPage("/history?type=movie");

    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Films" })).toHaveAttribute("aria-pressed", "true");
    expect(getWatchHistory).toHaveBeenLastCalledWith(
      25,
      0,
      expect.objectContaining({ type: "movie" })
    );
  });

  it("changes the address when the kind changes, without adding an entry for it", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Films" }));

    // The pill's choice lands in the address, and the write replaced the
    // entry rather than pushing one: one Back walks out of History instead
    // of undoing the filter.
    await waitFor(() => expect(screen.getByTestId("location")).toHaveTextContent("?type=movie"));
    await waitFor(() => expect(screen.getByTestId("nav-type")).toHaveTextContent("REPLACE"));
  });

  it("reads a kind it does not know as All, rather than inventing one", async () => {
    renderPage("/history?type=series");

    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");
    // The unknown value is not a filter: it never reaches the call.
    expect(getWatchHistory.mock.calls.at(-1)?.[2]?.type).toBeUndefined();
  });

  it("jumps to a month without adding an entry for it", async () => {
    const user = userEvent.setup();
    getWatchHistoryMonths.mockResolvedValue([{ month: "2026-11", events: 3 }]);
    renderPage();
    await screen.findByText("Alien");

    await user.selectOptions(
      await screen.findByRole("combobox", { name: "Jump to a month" }),
      "2026-11"
    );

    // The month is in the address as a replaced entry: one Back from a month
    // picked here walks out of the page, not back through every month
    // picked on the way.
    await waitFor(() =>
      expect(screen.getByTestId("location")).toHaveTextContent("?month=2026-11")
    );
    await waitFor(() => expect(screen.getByTestId("nav-type")).toHaveTextContent("REPLACE"));
  });

  it("carries an open panel's depth through a filter write", async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={[{ pathname: "/history", state: { title: "tt-alien" } }]}>
        <ToastProvider>
          <HistoryPage />
          <EntryStateProbe />
        </ToastProvider>
      </MemoryRouter>
    );
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: "Films" }));

    // The replace write handed the entry's state back: the panel's place in
    // the stack survives the filter change.
    await waitFor(() => expect(screen.getByTestId("entry-state")).toHaveTextContent("tt-alien"));
  });
});

describe("HistoryPage pull to refresh", () => {
  it("keeps a filtered list on screen, and settles once the answer is in", async () => {
    renderPage("/history?q=alien");
    await screen.findByText("Alien");

    let land: (rows: WatchEvent[]) => void = () => {};
    getWatchHistory.mockReturnValueOnce(new Promise((done) => (land = done)));
    const settled = vi.fn();
    act(() => {
      void Promise.resolve(currentRefresh()?.()).then(settled);
    });
    await act(() => Promise.resolve());
    expect(screen.getByText("Alien")).toBeInTheDocument();
    expect(settled).not.toHaveBeenCalled();

    await act(async () => land([SOLARIS]));
    expect(screen.getByText("Solaris")).toBeInTheDocument();
    expect(settled).toHaveBeenCalled();
  });
});
