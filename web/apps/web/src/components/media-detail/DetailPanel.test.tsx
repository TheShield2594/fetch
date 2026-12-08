import { useState } from "react";
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { type SearchResult, WATCH_STATE_STALE_EVENT, type WatchEvent } from "../../api";
import type { PanelDetail } from "./useDetailPanel";
import { DetailPanel } from "./DetailPanel";
import { copyText } from "../../utils/copyText";
import { loadRecentTitles } from "../../utils/recentTitles";

vi.mock("../../utils/copyText", () => ({ copyText: vi.fn() }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getCheckin: vi.fn(),
      getLists: vi.fn(),
      getItemLists: vi.fn(),
      getRating: vi.fn(),
      getItemTags: vi.fn(),
      getTags: vi.fn(),
      getWatchHistory: vi.fn(),
      deleteWatchEvent: vi.fn(),
      updateWatchEvent: vi.fn(),
      logWatch: vi.fn(),
      dropShow: vi.fn(),
      undropShow: vi.fn(),
      getWatchedEpisodes: vi.fn(),
      getSeasonEpisodes: vi.fn(),
      getTitleRatings: vi.fn(),
      getMdbListRatings: vi.fn(),
      getPlayback: vi.fn(),
      getPlaybackFor: vi.fn(),
      deletePlayback: vi.fn(),
      unmarkMovie: vi.fn(),
      getCollectionFor: vi.fn(),
      getVideos: vi.fn(),
      createList: vi.fn(),
      addToListBulk: vi.fn(),
    },
  };
});

// #1016: the lists shared with the profile, for Add to list.
vi.mock("../../api/listMembers", () => ({
  listMembersApi: { getSharedLists: vi.fn(), getItemListsWithShared: vi.fn() },
}));

const { api } = await import("../../api");
const { listMembersApi } = await import("../../api/listMembers");
const getCheckin = vi.mocked(api.getCheckin);
const getLists = vi.mocked(api.getLists);
const getItemLists = vi.mocked(listMembersApi.getItemListsWithShared);
const getRating = vi.mocked(api.getRating);
const getItemTags = vi.mocked(api.getItemTags);
const deleteWatchEvent = vi.mocked(api.deleteWatchEvent);

const MOVIE: SearchResult = {
  imdbId: "tt-solaris",
  type: "movie",
  name: "Solaris",
  year: 1972,
  poster: null,
  description: "A psychologist is sent to a station orbiting a distant planet.",
  genres: ["Sci-Fi"],
  rating: 8.1,
  inWatchlist: false,
  lists: [],
};

const SERIES: SearchResult = { ...MOVIE, imdbId: "tt-severance", type: "series", name: "Severance" };

const WATCH: WatchEvent = {
  id: "ev-1",
  imdbId: MOVIE.imdbId,
  type: "movie",
  name: "Solaris",
  watchedAt: "2026-01-02T20:00:00.000Z",
  dateUnknown: false,
};

const FULL_DETAIL: PanelDetail = {
  cast: [{ name: "Donatas Banionis", character: "Kris Kelvin", photo: null, order: 0 }],
  director: "Andrei Tarkovsky",
  providers: { flatrate: [{ id: 1, name: "Criterion Channel", logo: null }], free: [], ads: [], link: null },
  recommendations: [],
  recommendationsPending: false,
  collection: null,
  collectionPending: false,
  seasons: [],
  dropped: false,
};

function renderPanel(over: Partial<Parameters<typeof DetailPanel>[0]> = {}) {
  const props = {
    item: MOVIE,
    history: [WATCH],
    historyLoading: false,
    detail: null as PanelDetail | null,
    detailLoading: false,
    onClose: vi.fn(),
    onShowToast: vi.fn(),
    onHistoryChange: vi.fn(),
    onSelectItem: vi.fn(),
    ...over,
  };
  return { ...render(<DetailPanel {...props} />), props };
}

beforeEach(() => {
  getCheckin.mockResolvedValue({ checkin: null });
  getLists.mockResolvedValue({ lists: [] });
  getItemLists.mockResolvedValue({ lists: [] });
  vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({ lists: [] });
  getRating.mockResolvedValue({ rating: { rating: null } } as never);
  getItemTags.mockResolvedValue({ tags: [] });
  vi.mocked(api.getTags).mockResolvedValue({ tags: [] });
  vi.mocked(api.getWatchedEpisodes).mockResolvedValue({ episodes: [] } as never);
  vi.mocked(api.getTitleRatings).mockResolvedValue({ ratings: [] } as never);
  vi.mocked(api.getMdbListRatings).mockResolvedValue({ ratings: [] });
  vi.mocked(api.getPlayback).mockResolvedValue({ playback: [] });
  vi.mocked(api.getPlaybackFor).mockResolvedValue({ playback: null });
  vi.mocked(api.getVideos).mockResolvedValue({ videos: [] });
});

// The API composes cast, providers, recommendations, seasons and dropped state
// into one bundle, and its own tests cover a section of that bundle failing
// without taking the response with it. This is the client half: a bundle that
// arrived empty, or not at all, must leave a usable panel rather than a blank one.
describe("DetailPanel section degradation", () => {
  it("still shows the title and what it knows when the bundle never arrived", async () => {
    renderPanel();

    const dialog = await screen.findByRole("dialog", { name: "Solaris" });
    expect(dialog).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Solaris" })).toBeInTheDocument();
    expect(screen.getByText(/psychologist is sent to a station/i)).toBeInTheDocument();
    expect(screen.getByText("Watch history")).toBeInTheDocument();
    // The bundle's own sections are simply absent — not stuck on skeletons.
    expect(screen.queryByText("Cast")).not.toBeInTheDocument();
    expect(screen.queryByText("Where to Watch")).not.toBeInTheDocument();
    expect(screen.queryByText("More like this")).not.toBeInTheDocument();
  });

  // #502: a failed request is said out loud, with a way back, rather than
  // looking the same as a title TMDB knows nothing about.
  it("says the details couldn't load, and retries, when the bundle failed", async () => {
    const onRetryDetail = vi.fn();
    renderPanel({ detailFailed: true, onRetryDetail });

    expect(await screen.findByText("Couldn't load the details for this title.")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(onRetryDetail).toHaveBeenCalledTimes(1);
  });

  // #1106: a title opened from a feed that carries only its name.
  describe("while the bundle is out for a title known only by name", () => {
    const BARE: SearchResult = { ...SERIES, year: null, genres: [], description: null, rating: null };

    it("holds the fact row's and the overview's places with skeletons", async () => {
      renderPanel({ item: BARE, detailLoading: true });

      await screen.findByRole("dialog", { name: "Severance" });
      expect(screen.getByTestId("detail-facts-skeleton")).toBeInTheDocument();
      expect(screen.getByTestId("detail-overview-skeleton")).toBeInTheDocument();
    });

    it("leaves no skeleton once the bundle has failed", async () => {
      renderPanel({ item: BARE, detailLoading: false, detailFailed: true, onRetryDetail: vi.fn() });

      await screen.findByRole("dialog", { name: "Severance" });
      expect(screen.queryByTestId("detail-facts-skeleton")).not.toBeInTheDocument();
      expect(screen.queryByTestId("detail-overview-skeleton")).not.toBeInTheDocument();
    });

    it("shows what it already knows rather than a skeleton", async () => {
      renderPanel({ item: SERIES, detailLoading: true });

      await screen.findByRole("dialog", { name: "Severance" });
      expect(screen.queryByTestId("detail-facts-skeleton")).not.toBeInTheDocument();
      expect(screen.queryByTestId("detail-overview-skeleton")).not.toBeInTheDocument();
      expect(screen.getByText("1972")).toBeInTheDocument();
    });
  });

  // #1121: a cold `?title=` link knows only the id.
  describe("for a title known only by its id", () => {
    const COLD: SearchResult = { ...MOVIE, name: MOVIE.imdbId, description: null, year: null, genres: [], rating: null };

    it("shows a skeleton, not the id, while the bundle is out", async () => {
      renderPanel({ item: COLD, history: [], detailLoading: true });

      expect(await screen.findByRole("dialog", { name: "Loading title" })).toBeInTheDocument();
      expect(screen.getByRole("heading", { level: 2, name: "Loading title" })).toBeInTheDocument();
      expect(screen.getByTestId("detail-title-skeleton")).toBeInTheDocument();
      expect(screen.queryByText(MOVIE.imdbId)).not.toBeInTheDocument();
    });

    it("says the title is unknown, with Retry, when the bundle failed", async () => {
      const onRetryDetail = vi.fn();
      renderPanel({ item: COLD, history: [], detailFailed: true, onRetryDetail });

      expect(await screen.findByRole("heading", { level: 2, name: "Unknown title" })).toBeInTheDocument();
      expect(screen.getByRole("button", { name: "Retry" })).toBeInTheDocument();
      expect(screen.queryByText(MOVIE.imdbId)).not.toBeInTheDocument();
    });
  });

  it("draws the bundle's sections once it does arrive", async () => {
    renderPanel({ detail: FULL_DETAIL });

    expect(await screen.findByText("Donatas Banionis")).toBeInTheDocument();
    expect(screen.getByText("Criterion Channel")).toBeInTheDocument();
    expect(screen.getByText(/Andrei Tarkovsky/)).toBeInTheDocument();
  });

  it("keeps the drop control hidden while the dropped state is unknown", async () => {
    const user = userEvent.setup();
    const { rerender } = renderPanel({ item: SERIES });

    await screen.findByRole("dialog", { name: "Severance" });
    // A failed bundle leaves `dropped` unknown, and defaulting it to false would
    // offer to drop a show that is already dropped. The overflow is there for
    // the link, without the drop item.
    await user.click(screen.getByRole("button", { name: "More actions" }));
    expect(screen.getByRole("button", { name: "Copy link" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /drop/i })).not.toBeInTheDocument();
    await user.keyboard("{Escape}");

    rerender(
      <DetailPanel
        item={SERIES}
        history={[]}
        historyLoading={false}
        detail={FULL_DETAIL}
        detailLoading={false}
        onClose={vi.fn()}
        onShowToast={vi.fn()}
        onHistoryChange={vi.fn()}
        onSelectItem={vi.fn()}
      />
    );

    // In the overflow, not on the panel: nothing says "drop" until it is opened.
    const more = await screen.findByRole("button", { name: "More actions" });
    expect(screen.queryByRole("button", { name: /drop/i })).not.toBeInTheDocument();
    await user.click(more);
    expect(screen.getByRole("button", { name: /Drop this show/ })).toBeInTheDocument();

    // Choosing it closes the overflow, and focus goes back to its trigger
    // rather than to nowhere.
    vi.mocked(api.dropShow).mockResolvedValue(undefined as never);
    await user.click(screen.getByRole("button", { name: /Drop this show/ }));
    expect(more).toHaveFocus();
  });

  it("survives the sections that fetch for themselves failing", async () => {
    getLists.mockRejectedValue(new Error("Lists unavailable"));
    getItemTags.mockRejectedValue(new Error("Tags unavailable"));
    getCheckin.mockRejectedValue(new Error("Check-in unavailable"));
    renderPanel({ detail: FULL_DETAIL });

    expect(await screen.findByRole("heading", { name: "Solaris" })).toBeInTheDocument();
    expect(screen.getByText("Watch history")).toBeInTheDocument();
    expect(screen.getByText("Donatas Banionis")).toBeInTheDocument();
  });
});

describe("DetailPanel watch history", () => {
  it("hands the shortened history back to the page and offers the way back", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Remove watch of Solaris" }));

    await waitFor(() => expect(props.onHistoryChange).toHaveBeenCalledWith([]));
    expect(deleteWatchEvent).toHaveBeenCalledWith(WATCH.id);
    expect(props.onShowToast).toHaveBeenCalledWith(
      "Watch removed",
      "info",
      expect.objectContaining({ action: expect.objectContaining({ label: "Undo" }) })
    );
  });

  it("keeps the row when the delete fails", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockRejectedValue(new Error("nope"));
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Remove watch of Solaris" }));

    await waitFor(() =>
      expect(props.onShowToast).toHaveBeenCalledWith("Failed to remove watch event", "error")
    );
    expect(props.onHistoryChange).not.toHaveBeenCalled();
  });
});

describe("DetailPanel watch history: rewatches (#1306)", () => {
  it("marks a rewatch in the panel's history", async () => {
    renderPanel({ history: [{ ...WATCH, id: "ev-2", rewatch: true }, WATCH] });

    expect(await screen.findAllByText("Rewatch")).toHaveLength(1);
  });
});

describe("DetailPanel watch history: Edit date (#1303)", () => {
  it("saves the new date and reloads the history", async () => {
    const user = userEvent.setup();
    const moved = { ...WATCH, watchedAt: new Date(2025, 11, 24, 21, 30).toISOString() };
    vi.mocked(api.updateWatchEvent).mockResolvedValue({ watchEvent: moved });
    vi.mocked(api.getWatchHistory).mockResolvedValue([moved]);
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Edit date of Solaris" }));
    const field = screen.getByLabelText("When you watched Solaris");
    fireEvent.change(field, { target: { value: "2025-12-24T21:30" } });
    await user.click(screen.getByRole("button", { name: "Save date" }));

    await waitFor(() => expect(props.onHistoryChange).toHaveBeenCalledWith([moved]));
    expect(api.updateWatchEvent).toHaveBeenCalledWith(WATCH.id, {
      watchedAt: new Date(2025, 11, 24, 21, 30).toISOString(),
      dateUnknown: false,
    });
    expect(api.getWatchHistory).toHaveBeenCalledWith(50, 0, { imdbId: MOVIE.imdbId });
    expect(props.onShowToast).toHaveBeenCalledWith("Date changed", "success");
    expect(screen.queryByRole("button", { name: "Save date" })).not.toBeInTheDocument();
  });

  it("keeps the form open when the save fails", async () => {
    const user = userEvent.setup();
    vi.mocked(api.updateWatchEvent).mockRejectedValue(new Error("Nope"));
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Edit date of Solaris" }));
    await user.click(screen.getByRole("checkbox", { name: "Date unknown" }));
    await user.click(screen.getByRole("button", { name: "Save date" }));

    await waitFor(() => expect(props.onShowToast).toHaveBeenCalledWith("Nope", "error"));
    expect(api.updateWatchEvent).toHaveBeenCalledWith(WATCH.id, { dateUnknown: true });
    expect(screen.getByRole("button", { name: "Save date" })).toBeInTheDocument();
    expect(props.onHistoryChange).not.toHaveBeenCalled();
  });

  it("refuses a date in the future without asking the server", async () => {
    const user = userEvent.setup();
    renderPanel();

    await user.click(await screen.findByRole("button", { name: "Edit date of Solaris" }));
    fireEvent.change(screen.getByLabelText("When you watched Solaris"), { target: { value: "2999-01-01T10:00" } });
    await user.click(screen.getByRole("button", { name: "Save date" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("That's in the future.");
    expect(api.updateWatchEvent).not.toHaveBeenCalled();
  });
});

/**
 * The panel with its history held in state, as `useDetailPanel` holds it, so
 * what the panel hands back through `onHistoryChange` is what it draws next.
 */
function HistoryHarness({ initial, onShowToast }: { initial: WatchEvent[]; onShowToast: () => void }) {
  const [history, setHistory] = useState(initial);
  return (
    <DetailPanel
      item={MOVIE}
      history={history}
      historyLoading={false}
      detail={null}
      detailLoading={false}
      onClose={() => undefined}
      onShowToast={onShowToast}
      onHistoryChange={setHistory}
      onSelectItem={() => undefined}
    />
  );
}

const plays = (from: number, count: number): WatchEvent[] =>
  Array.from({ length: count }, (_, i) => ({
    ...WATCH,
    id: `ev-${from + i}`,
    watchedAt: new Date(Date.UTC(2026, 0, 1) - (from + i) * 86_400_000).toISOString(),
  }));

describe("DetailPanel history notes and paging (#1305)", () => {
  it("adds a note to a play and shows it on the row", async () => {
    const user = userEvent.setup();
    const onShowToast = vi.fn();
    vi.mocked(api.updateWatchEvent).mockResolvedValue({ watchEvent: { ...WATCH, note: "Slow and great" } });
    render(<HistoryHarness initial={[WATCH]} onShowToast={onShowToast} />);

    await user.click(await screen.findByRole("button", { name: "Add note to Solaris" }));
    await user.type(screen.getByLabelText("Note on Solaris"), "  Slow and great ");
    await user.click(screen.getByRole("button", { name: "Save note" }));

    expect(await screen.findByText("Slow and great")).toBeInTheDocument();
    expect(api.updateWatchEvent).toHaveBeenCalledWith(WATCH.id, { note: "Slow and great" });
    expect(onShowToast).toHaveBeenCalledWith("Note saved", "success");
    expect(screen.queryByLabelText("Note on Solaris")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Edit note on Solaris" })).toBeInTheDocument();
  });

  it("removes a note by saving it empty", async () => {
    const user = userEvent.setup();
    const onShowToast = vi.fn();
    vi.mocked(api.updateWatchEvent).mockResolvedValue({ watchEvent: { ...WATCH, note: null } });
    render(<HistoryHarness initial={[{ ...WATCH, note: "Too long" }]} onShowToast={onShowToast} />);

    expect(await screen.findByText("Too long")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Edit note on Solaris" }));
    await user.clear(screen.getByLabelText("Note on Solaris"));
    await user.click(screen.getByRole("button", { name: "Save note" }));

    await waitFor(() => expect(screen.queryByText("Too long")).not.toBeInTheDocument());
    expect(api.updateWatchEvent).toHaveBeenCalledWith(WATCH.id, { note: null });
    expect(onShowToast).toHaveBeenCalledWith("Note removed", "success");
  });

  it("offers Show more after a full page, fetches the next one, and stops at a short page", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getWatchHistory).mockResolvedValue(plays(50, 12));
    render(<HistoryHarness initial={plays(0, 50)} onShowToast={vi.fn()} />);

    expect(await screen.findAllByRole("button", { name: "Remove watch of Solaris" })).toHaveLength(50);
    await user.click(screen.getByRole("button", { name: "Show more" }));

    await waitFor(() => expect(screen.getAllByRole("button", { name: "Remove watch of Solaris" })).toHaveLength(62));
    expect(api.getWatchHistory).toHaveBeenCalledWith(50, 50, { imdbId: MOVIE.imdbId });
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
  });

  it("does not list a play twice when the next page overlaps the last", async () => {
    const user = userEvent.setup();
    // A play logged elsewhere moved everything down one.
    vi.mocked(api.getWatchHistory).mockResolvedValue(plays(49, 50));
    render(<HistoryHarness initial={plays(0, 50)} onShowToast={vi.fn()} />);

    await user.click(await screen.findByRole("button", { name: "Show more" }));

    await waitFor(() => expect(screen.getAllByRole("button", { name: "Remove watch of Solaris" })).toHaveLength(99));
    expect(screen.getByRole("button", { name: "Show more" })).toBeInTheDocument();
  });

  it("keeps Show more after a play is deleted from a full first page", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    render(<HistoryHarness initial={plays(0, 50)} onShowToast={vi.fn()} />);

    const rows = await screen.findAllByRole("button", { name: "Remove watch of Solaris" });
    await user.click(rows[0]!);

    await waitFor(() => expect(screen.getAllByRole("button", { name: "Remove watch of Solaris" })).toHaveLength(49));
    expect(screen.getByRole("button", { name: "Show more" })).toBeInTheDocument();
  });

  it("has no Show more when the first page was short", async () => {
    render(<HistoryHarness initial={plays(0, 3)} onShowToast={vi.fn()} />);
    expect(await screen.findAllByRole("button", { name: "Remove watch of Solaris" })).toHaveLength(3);
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
  });
});

describe("DetailPanel dismissal", () => {
  it("closes on the close button", async () => {
    const user = userEvent.setup();
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Close detail panel" }));

    // Closing is animated, and jsdom runs no animations — the hook's fallback
    // timer is what closes it here, as it would in a browser that dropped the
    // animation.
    await waitFor(() => expect(props.onClose).toHaveBeenCalled(), { timeout: 1000 });
  });

  // 36×36, and on a phone the panel is full-screen — so this X is the only way
  // out besides the back gesture, and a miss lands on the poster behind it.
  // `.tap-target` is what takes it to 44 on a touch screen without redrawing it.
  it("gives the close button a full-size touch target", async () => {
    renderPanel();

    const close = await screen.findByRole("button", { name: "Close detail panel" });

    expect(close.className).toContain("tap-target");
  });

  it("closes on Escape", async () => {
    const user = userEvent.setup();
    const { props } = renderPanel();
    await screen.findByRole("dialog", { name: "Solaris" });

    await user.keyboard("{Escape}");

    await waitFor(() => expect(props.onClose).toHaveBeenCalled(), { timeout: 1000 });
  });
});

describe("DetailPanel MDBList ratings", () => {
  it("shows the profile's MDBList ratings in the order it gave them, in place of the title's own scores", async () => {
    vi.mocked(api.getMdbListRatings).mockResolvedValue({
      ratings: [
        { source: "tomatoes", value: 92, certified: true },
        { source: "imdb", value: 8.1, certified: false },
        { source: "letterboxd", value: 4.2, certified: false },
      ],
    });
    renderPanel({ item: { ...MOVIE, imdbRating: 7.9, rtScore: 50 } });

    const row = await screen.findByRole("list", { name: "Ratings from MDBList" });
    const items = within(row).getAllByRole("listitem");
    expect(items.map((item) => item.textContent)).toEqual(["92%", "IMDb8.1/10", "LB4.2/5"]);
    expect(within(row).getByRole("img", { name: "Rotten Tomatoes, Certified Fresh 92%" })).toBeInTheDocument();
    expect(within(row).getByRole("link", { name: /IMDb 8\.1 out of 10/ })).toHaveAttribute(
      "href",
      "https://www.imdb.com/title/tt-solaris/"
    );
    // The OMDb score isn't drawn beside MDBList's own.
    expect(screen.queryByText("7.9")).not.toBeInTheDocument();
    expect(api.getMdbListRatings).toHaveBeenCalledWith("movie", "tt-solaris");
  });

  it("keeps the title's own scores when the profile has no MDBList ratings", async () => {
    renderPanel({ item: { ...MOVIE, imdbRating: 7.9 } });

    expect(await screen.findByText("7.9")).toBeInTheDocument();
    expect(screen.queryByRole("list", { name: "Ratings from MDBList" })).not.toBeInTheDocument();
  });
});

const SEASONS_DETAIL: PanelDetail = {
  ...FULL_DETAIL,
  seasons: [
    { seasonNumber: 1, name: "Season 1", episodeCount: 9, airYear: 2022, poster: null },
    { seasonNumber: 2, name: "Season 2", episodeCount: 10, airYear: 2025, poster: null },
  ],
};

const EPISODE_WATCH: WatchEvent = {
  id: "ev-2",
  imdbId: SERIES.imdbId,
  type: "episode",
  name: "Severance",
  season: 1,
  episode: 9,
  watchedAt: "2026-01-02T20:00:00.000Z",
  dateUnknown: false,
};

// The panel used to offer "Log a watch" twice and check-in twice, and gave a
// rare destructive action a section of its own above the episode list.
describe("DetailPanel actions", () => {
  beforeEach(() => {
    vi.mocked(api.getSeasonEpisodes).mockResolvedValue({ episodes: [] });
  });

  it("offers marking watched and watching now once each, each in words", async () => {
    renderPanel({ detail: FULL_DETAIL });

    await screen.findByText("Donatas Banionis");
    expect(screen.getAllByRole("button", { name: /^mark watched$/i })).toHaveLength(1);
    expect(screen.getAllByRole("button", { name: /now$/i })).toHaveLength(1);
    expect(screen.getByRole("button", { name: /now$/i })).toHaveTextContent("Watching now");
  });

  it("puts the episode list ahead of the overview on a series", async () => {
    renderPanel({ item: SERIES, history: [], detail: SEASONS_DETAIL });

    const seasons = await screen.findByText("Seasons");
    const overview = screen.getByText("Overview");
    const orderOf = (el: HTMLElement) => {
      const cls = el.closest('[class*="order-"]')?.className ?? "";
      return Number(/(?:^|\s)order-(\d+)/.exec(cls)?.[1]);
    };
    // The sections are one column ordered with CSS, so the order is the class.
    expect(orderOf(seasons)).toBeLessThan(orderOf(overview));
  });

  it("opens the watch dialog on the next episode, bounded by the show's seasons", async () => {
    const user = userEvent.setup();
    vi.mocked(api.logWatch).mockResolvedValue(undefined as never);
    vi.mocked(api.getWatchHistory).mockResolvedValue([]);
    renderPanel({ item: SERIES, history: [EPISODE_WATCH], detail: SEASONS_DETAIL });

    // Season 1 is finished, so the next one up is the start of season 2.
    await user.click(await screen.findByRole("button", { name: "Mark S2 E1 watched" }));

    const season = (await screen.findByLabelText("Season")) as HTMLSelectElement;
    const episode = screen.getByLabelText("Episode") as HTMLSelectElement;
    expect(season.value).toBe("2");
    expect(within(season).getAllByRole("option").map((o) => o.textContent)).toEqual(["Season 1", "Season 2"]);
    expect(within(episode).getAllByRole("option")).toHaveLength(10);

    await user.selectOptions(season, "1");
    expect(within(episode).getAllByRole("option")).toHaveLength(9);
    await user.selectOptions(episode, "9");
    await user.click(screen.getByRole("button", { name: "Just now" }));

    await waitFor(() =>
      expect(api.logWatch).toHaveBeenCalledWith(
        expect.objectContaining({ type: "episode", seriesImdbId: SERIES.imdbId, season: 1, episode: 9 })
      )
    );
  });

  // The season list keeps its ticks in its own state; a watch logged through
  // the panel's own button used to leave them, and the ruler, where they were.
  it("re-reads the episode ticks after logging a watch from the panel's own button", async () => {
    const user = userEvent.setup();
    vi.mocked(api.logWatch).mockResolvedValue(undefined as never);
    vi.mocked(api.getWatchHistory).mockResolvedValue([]);
    const getWatchedEpisodes = vi.mocked(api.getWatchedEpisodes);
    renderPanel({ item: SERIES, history: [EPISODE_WATCH], detail: SEASONS_DETAIL });

    await user.click(await screen.findByRole("button", { name: "Mark S2 E1 watched" }));
    await waitFor(() => expect(getWatchedEpisodes).toHaveBeenCalled());
    const reads = getWatchedEpisodes.mock.calls.length;
    getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 2, episode: 1 }] } as never);
    await user.click(screen.getByRole("button", { name: "Just now" }));

    await waitFor(() => expect(getWatchedEpisodes.mock.calls.length).toBe(reads + 1));
    expect(await screen.findByRole("button", { name: /Season 2, 1 of 10 episodes watched/ })).toBeInTheDocument();
  });

  it("tells the episode ticks when a watch is removed from the panel's history", async () => {
    const user = userEvent.setup();
    deleteWatchEvent.mockResolvedValue(undefined as never);
    const stale = vi.fn();
    window.addEventListener(WATCH_STATE_STALE_EVENT, stale);
    try {
      renderPanel({ item: SERIES, history: [EPISODE_WATCH], detail: SEASONS_DETAIL });
      await user.click(await screen.findByRole("button", { name: /^Remove watch of Severance/ }));
      await waitFor(() => expect(stale).toHaveBeenCalledTimes(1));
    } finally {
      window.removeEventListener(WATCH_STATE_STALE_EVENT, stale);
    }
  });

  it("links to TMDB from the ratings row", async () => {
    renderPanel({ item: { ...MOVIE, imdbRating: 7.9, tmdbId: 593 } });

    const link = await screen.findByRole("link", { name: "View on TMDB" });
    expect(link).toHaveAttribute("href", "https://www.themoviedb.org/movie/593");
    // Inside the row the scores are in, not in one of its own.
    expect(link.parentElement).toContainElement(screen.getByText("7.9"));
  });
});

// A title reached by URL, a recommendation hop or a Stats poster arrives with
// `lists: []`, whatever lists it is really on.
// #1111: every title can be passed on.
describe("DetailPanel share and copy link", () => {
  it("offers the overflow on a film, and copies a link that reopens the title", async () => {
    const user = userEvent.setup();
    vi.mocked(copyText).mockResolvedValue(undefined);
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    await user.click(screen.getByRole("button", { name: "Copy link" }));

    expect(copyText).toHaveBeenCalledWith(`${window.location.origin}${window.location.pathname}?title=movie%3Att-solaris`);
    await waitFor(() => expect(props.onShowToast).toHaveBeenCalledWith("Link copied", "success"));
  });

  it("says so when the copy fails", async () => {
    const user = userEvent.setup();
    vi.mocked(copyText).mockRejectedValue(new Error("Copy failed"));
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    await user.click(screen.getByRole("button", { name: "Copy link" }));

    await waitFor(() => expect(props.onShowToast).toHaveBeenCalledWith("Couldn't copy the link", "error"));
  });

  it("hides Share where the Web Share API is missing", async () => {
    const user = userEvent.setup();
    expect("share" in navigator).toBe(false);
    renderPanel();

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    expect(screen.queryByRole("button", { name: /Share/ })).not.toBeInTheDocument();
  });

  it("shares the title and its link where the Web Share API exists", async () => {
    const user = userEvent.setup();
    const share = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, "share", { value: share, configurable: true });
    try {
      renderPanel();
      await user.click(await screen.findByRole("button", { name: "More actions" }));
      await user.click(screen.getByRole("button", { name: "Share…" }));
      expect(share).toHaveBeenCalledWith({ title: "Solaris", url: expect.stringContaining("?title=movie%3Att-solaris") });
    } finally {
      delete (navigator as { share?: unknown }).share;
    }
  });
});

// #1115
describe("DetailPanel logo and next episode", () => {
  it("shows the logo art in place of the title, keeping the heading and the dialog's name", async () => {
    renderPanel({ item: { ...MOVIE, logo: "https://image.tmdb.org/t/p/w500/logo.png" } });

    expect(await screen.findByRole("dialog", { name: "Solaris" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Solaris" })).toBeInTheDocument();
    expect(screen.getByTestId("detail-title-logo")).toHaveAttribute("src", "https://image.tmdb.org/t/p/w500/logo.png");
  });

  it("falls back to the set title when the logo cannot load", async () => {
    renderPanel({ item: { ...MOVIE, logo: "https://image.tmdb.org/t/p/w500/broken.png" } });

    const logo = await screen.findByTestId("detail-title-logo");
    logo.dispatchEvent(new Event("error"));
    await waitFor(() => expect(screen.queryByTestId("detail-title-logo")).not.toBeInTheDocument());
    expect(screen.getByRole("heading", { level: 2, name: "Solaris" })).toHaveTextContent("Solaris");
  });

  it("says when a series' next episode airs", async () => {
    const today = new Date();
    const airDate = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
    renderPanel({ item: { ...SERIES, nextEpisode: { season: 2, episode: 5, name: "Next", airDate } }, history: [] });

    expect(await screen.findByText("Next: S2 E5 airs today")).toBeInTheDocument();
  });

  it("shows neither for a title without them", async () => {
    renderPanel({ item: SERIES, history: [] });

    await screen.findByRole("dialog", { name: "Severance" });
    expect(screen.queryByTestId("detail-title-logo")).not.toBeInTheDocument();
    expect(screen.queryByText(/^Next: /)).not.toBeInTheDocument();
  });
});

// #1119
describe("DetailPanel resume point", () => {
  const POINT = {
    id: "pb-1",
    type: "movie" as const,
    imdbId: MOVIE.imdbId,
    season: null,
    episode: null,
    progress: 60,
    positionSeconds: 3600,
    durationSeconds: 6120,
    pausedAt: "2026-12-01T20:00:00.000Z",
    name: "Solaris",
    poster: null,
  };

  it("shows a film's time left", async () => {
    vi.mocked(api.getPlaybackFor).mockResolvedValue({ playback: POINT });
    renderPanel();

    expect(await screen.findByText("42 min left")).toBeInTheDocument();
    expect(api.getPlaybackFor).toHaveBeenCalledWith(MOVIE.imdbId, undefined, expect.any(AbortSignal));
  });

  it("shows a series' newest paused episode", async () => {
    vi.mocked(api.getPlayback).mockResolvedValue({
      playback: [
        { ...POINT, id: "other", type: "episode", imdbId: "tt-other", season: 1, episode: 1 },
        { ...POINT, id: "pb-2", type: "episode", imdbId: SERIES.imdbId, season: 2, episode: 3 },
        { ...POINT, id: "pb-old", type: "episode", imdbId: SERIES.imdbId, season: 1, episode: 9 },
      ],
    });
    renderPanel({ item: SERIES, history: [] });

    expect(await screen.findByText("Paused at S2 E3 · 42 min left")).toBeInTheDocument();
  });

  it("falls back to the percentage, and shows nothing when there is no resume point", async () => {
    vi.mocked(api.getPlaybackFor).mockResolvedValue({ playback: { ...POINT, positionSeconds: null, durationSeconds: null } });
    const { unmount } = renderPanel();
    expect(await screen.findByText("60% watched")).toBeInTheDocument();
    unmount();

    vi.mocked(api.getPlaybackFor).mockResolvedValue({ playback: null });
    renderPanel();
    await screen.findByRole("dialog", { name: "Solaris" });
    await waitFor(() => expect(api.getPlaybackFor).toHaveBeenCalledTimes(2));
    expect(screen.queryByTestId("resume-point")).not.toBeInTheDocument();
  });

  it("marks an episode as finished: logs it, removes the resume point and refreshes the history", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getPlayback).mockResolvedValue({
      playback: [{ ...POINT, id: "pb-2", type: "episode", imdbId: SERIES.imdbId, season: 2, episode: 3 }],
    });
    vi.mocked(api.logWatch).mockResolvedValue({ watchEvent: { id: "ev-9" } });
    vi.mocked(api.deletePlayback).mockResolvedValue(undefined);
    vi.mocked(api.getWatchHistory).mockResolvedValue([WATCH]);
    const { props } = renderPanel({ item: SERIES, history: [] });

    await user.click(await screen.findByRole("button", { name: "Mark as finished" }));

    await waitFor(() => expect(api.deletePlayback).toHaveBeenCalledWith("pb-2"));
    expect(api.logWatch).toHaveBeenCalledWith(
      expect.objectContaining({ type: "episode", imdbId: SERIES.imdbId, seriesImdbId: SERIES.imdbId, season: 2, episode: 3 })
    );
    await waitFor(() => expect(props.onHistoryChange).toHaveBeenCalledWith([WATCH]));
    expect(screen.queryByTestId("resume-point")).not.toBeInTheDocument();
  });

  it("keeps the line and says so when marking fails", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getPlaybackFor).mockResolvedValue({ playback: POINT });
    vi.mocked(api.logWatch).mockRejectedValue(new Error("offline"));
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Mark as finished" }));

    await waitFor(() => expect(props.onShowToast).toHaveBeenCalledWith("Couldn't mark it as finished", "error"));
    expect(api.deletePlayback).not.toHaveBeenCalled();
    expect(screen.getByTestId("resume-point")).toBeInTheDocument();
  });
});

// #1087
describe("DetailPanel hero", () => {
  it("fades the backdrop in over a small blurred rendition once it loads", async () => {
    renderPanel({ item: { ...MOVIE, background: "https://image.tmdb.org/t/p/w500/solaris.jpg" } });

    const backdrop = await screen.findByTestId("detail-hero-backdrop");
    expect(screen.getByTestId("detail-hero-placeholder")).toHaveAttribute("src", "https://image.tmdb.org/t/p/w300/solaris.jpg");
    expect(backdrop).toHaveClass("opacity-0");

    backdrop.dispatchEvent(new Event("load"));

    await waitFor(() => expect(backdrop).toHaveClass("opacity-100"));
  });

  it("closes with its own exit where there is nothing to morph back to", async () => {
    const user = userEvent.setup();
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "Close detail panel" }));

    // jsdom runs no animations; the exit's fallback timer closes it.
    await waitFor(() => expect(props.onClose).toHaveBeenCalledOnce());
  });
});

// #1112
describe("DetailPanel film watched state", () => {
  const OLDER: WatchEvent = { ...WATCH, id: "ev-0", watchedAt: "2025-06-01T20:00:00.000Z", note: "With Ana" };

  it("says when a watched film was last watched, and how many times", async () => {
    renderPanel({ history: [WATCH, OLDER] });

    expect(await screen.findByText(/^Watched on .* · 2 times$/)).toBeInTheDocument();
  });

  it("shows no line, and no Mark unwatched, for a film never watched", async () => {
    const user = userEvent.setup();
    renderPanel({ history: [] });

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    expect(screen.queryByText(/^Watched/)).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Mark unwatched/ })).not.toBeInTheDocument();
  });

  it("marks it unwatched, and Undo logs every play back", async () => {
    const user = userEvent.setup();
    vi.mocked(api.unmarkMovie).mockResolvedValue(undefined);
    vi.mocked(api.logWatch).mockResolvedValue({ watchEvent: { id: "new" } });
    vi.mocked(api.getWatchHistory).mockResolvedValue([WATCH, OLDER]);
    const { props } = renderPanel({ history: [WATCH, OLDER] });

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    await user.click(screen.getByRole("button", { name: /Mark unwatched/ }));

    await waitFor(() => expect(api.unmarkMovie).toHaveBeenCalledWith(MOVIE.imdbId));
    expect(props.onHistoryChange).toHaveBeenCalledWith([]);
    const [message, kind, options] = vi.mocked(props.onShowToast).mock.lastCall!;
    expect([message, kind]).toEqual(["Marked unwatched", "info"]);

    options?.action?.onAction();
    await waitFor(() => expect(api.logWatch).toHaveBeenCalledTimes(2));
    expect(vi.mocked(api.logWatch).mock.calls.map(([payload]) => [payload.watchedAt, payload.note])).toEqual([
      [OLDER.watchedAt, "With Ana"],
      [WATCH.watchedAt, null],
    ]);
    await waitFor(() => expect(props.onHistoryChange).toHaveBeenLastCalledWith([WATCH, OLDER]));
  });

  it("keeps the history and says so when the unmark fails", async () => {
    const user = userEvent.setup();
    vi.mocked(api.unmarkMovie).mockRejectedValue(new Error("offline"));
    const { props } = renderPanel();

    await user.click(await screen.findByRole("button", { name: "More actions" }));
    await user.click(screen.getByRole("button", { name: /Mark unwatched/ }));

    await waitFor(() => expect(props.onShowToast).toHaveBeenCalledWith("Couldn't mark it unwatched", "error"));
    expect(props.onHistoryChange).not.toHaveBeenCalled();
  });
});

// #1093
describe("DetailPanel trailer", () => {
  const TRAILER = { key: "official001", name: "Official Trailer", site: "YouTube" as const };
  const renderInRouter = (over: Partial<Parameters<typeof DetailPanel>[0]> = {}) =>
    render(
      <MemoryRouter>
        <DetailPanel
          item={MOVIE}
          history={[]}
          historyLoading={false}
          detail={FULL_DETAIL}
          detailLoading={false}
          onClose={vi.fn()}
          onShowToast={vi.fn()}
          onHistoryChange={vi.fn()}
          onSelectItem={vi.fn()}
          {...over}
        />
      </MemoryRouter>
    );

  it("offers no trailer for a title without one, and asks only once the bundle is in", async () => {
    renderPanel({ detailLoading: true });
    await screen.findByRole("dialog", { name: "Solaris" });
    expect(api.getVideos).not.toHaveBeenCalled();
    expect(screen.queryByRole("button", { name: "Play trailer" })).not.toBeInTheDocument();
  });

  it("plays the trailer in an overlay only once asked, from YouTube's no-cookie host", async () => {
    const user = userEvent.setup();
    vi.mocked(api.getVideos).mockResolvedValue({ videos: [TRAILER] });
    const { container } = renderInRouter();

    const button = await screen.findByRole("button", { name: "Play trailer" });
    expect(container.ownerDocument.querySelector("iframe")).toBeNull();

    await user.click(button);
    const frame = await screen.findByTitle("Solaris: Official Trailer");
    expect(frame).toHaveAttribute("src", "https://www.youtube-nocookie.com/embed/official001?autoplay=1");

    // Escape closes the trailer and leaves the panel.
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByTitle("Solaris: Official Trailer")).not.toBeInTheDocument());
    expect(screen.getByRole("dialog", { name: "Solaris" })).toBeInTheDocument();
  });
});

describe("DetailPanel list membership", () => {
  it("asks which lists the title is on rather than trusting what the opener knew", async () => {
    getLists.mockResolvedValue({
      lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }],
    } as Awaited<ReturnType<typeof api.getLists>>);
    getItemLists.mockResolvedValue({
      lists: [{ listId: "wl", listName: "Watchlist", listKind: "watchlist", type: "movie", addedAt: "2026-01-01T00:00:00.000Z" }],
    });
    renderPanel();

    expect(await screen.findByRole("button", { name: "Remove from Watchlist" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Add Solaris to Watchlist" })).toBeNull();
    expect(getItemLists).toHaveBeenCalledWith(MOVIE.imdbId);
  });

  // #1016: a list shared to edit is somewhere to add a title; one shared to view isn't.
  it("offers the lists shared with the profile to edit, under Shared with you", async () => {
    const user = userEvent.setup();
    getLists.mockResolvedValue({
      lists: [
        { id: "wl", name: "Watchlist", kind: "watchlist", itemCount: 0 },
        { id: "mine", name: "Mine", kind: "custom", itemCount: 0 },
      ],
    });
    vi.mocked(listMembersApi.getSharedLists).mockResolvedValue({
      lists: [
        { id: "ed", name: "Movie night", kind: "custom", itemCount: 1, role: "edit", owner: { profileId: "p", name: "Sam" } },
        { id: "vw", name: "Sam's picks", kind: "custom", itemCount: 1, role: "view", owner: { profileId: "p", name: "Sam" } },
      ],
    });
    getItemLists.mockResolvedValue({ lists: [] });
    renderPanel();

    await user.click(await screen.findByRole("button", { name: "Add to list" }));
    const panel = screen.getByRole("group", { name: "Add Solaris to a list" });
    const rows = within(panel).getAllByRole("button").map((button) => button.textContent);
    expect(rows.slice(0, 2)).toEqual(["Mine", "Movie night"]);
    expect(within(panel).getByText("Shared with you")).toBeInTheDocument();
    expect(within(panel).queryByText("Sam's picks")).toBeNull();
  });

  it("offers the Watchlist as an outline pill, not a red button, when the title is not on it", async () => {
    getLists.mockResolvedValue({
      lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }],
    } as Awaited<ReturnType<typeof api.getLists>>);
    getItemLists.mockResolvedValue({ lists: [] });
    renderPanel();

    const add = await screen.findByRole("button", { name: "Add Solaris to Watchlist" });
    expect(add).toHaveTextContent("Add to Watchlist");
    expect(add.className).not.toMatch(/accent|btn-primary/);
    expect(add.querySelector("svg.lucide-bookmark")).not.toBeNull();
    // Red is the panel's one primary action, and only that.
    expect(screen.getByRole("button", { name: /^Mark watched$/ })).toHaveClass("btn-primary");
  });

  it("shows the Watchlist as a check-and-× chip, like any list, when the title is on it", async () => {
    getLists.mockResolvedValue({
      lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }],
    } as Awaited<ReturnType<typeof api.getLists>>);
    getItemLists.mockResolvedValue({
      lists: [{ listId: "wl", listName: "Watchlist", listKind: "watchlist", type: "movie", addedAt: "2026-01-01T00:00:00.000Z" }],
    });
    renderPanel();

    const chip = await screen.findByRole("button", { name: "Remove from Watchlist" });
    expect(chip).toHaveClass("status-chip", "status-chip--ok");
    expect(chip.querySelector("svg.lucide-check")).not.toBeNull();
    expect(chip.querySelector("svg.lucide-x")).not.toBeNull();
  });

  it("keeps what it was given when the membership request fails", async () => {
    getLists.mockResolvedValue({
      lists: [{ id: "wl", name: "Watchlist", kind: "watchlist" }],
    } as Awaited<ReturnType<typeof api.getLists>>);
    getItemLists.mockRejectedValue(new Error("offline"));
    renderPanel({ item: { ...MOVIE, lists: ["wl"] } });

    expect(await screen.findByRole("button", { name: "Remove from Watchlist" })).toBeInTheDocument();
  });
});

// #1015
describe("DetailPanel franchise", () => {
  const FRANCHISE = {
    id: 10194,
    name: "Toy Story Collection",
    parts: [
      { imdbId: "tt0114709", name: "Toy Story", year: 1995, poster: null },
      { imdbId: "tt0120363", name: "Toy Story 2", year: 1999, poster: null },
      { imdbId: "tt0435761", name: "Toy Story 3", year: 2010, poster: null },
    ],
  };
  const TOY_STORY_2: SearchResult = { ...MOVIE, imdbId: "tt0120363", name: "Toy Story 2", year: 1999 };

  const renderFranchise = (over: Partial<Parameters<typeof DetailPanel>[0]> = {}) => {
    const props = {
      item: TOY_STORY_2,
      history: [],
      historyLoading: false,
      detail: { ...FULL_DETAIL, collection: FRANCHISE } as PanelDetail | null,
      detailLoading: false,
      onClose: vi.fn(),
      onShowToast: vi.fn(),
      onHistoryChange: vi.fn(),
      onSelectItem: vi.fn(),
      ...over,
    };
    render(
      <MemoryRouter>
        <DetailPanel {...props} />
      </MemoryRouter>
    );
    return props;
  };

  it("shows the franchise's films in order, the open one marked, the others opening their panels", async () => {
    const props = renderFranchise();

    const section = await screen.findByTestId("collection-section");
    expect(within(section).getByText("Part of Toy Story Collection")).toBeInTheDocument();
    const text = section.textContent ?? "";
    expect(text.indexOf("Toy Story1995")).toBeGreaterThan(-1);
    expect(text.indexOf("Toy Story1995")).toBeLessThan(text.indexOf("Toy Story 2"));
    expect(text.indexOf("Toy Story 2")).toBeLessThan(text.indexOf("Toy Story 3"));
    expect(within(section).getByText(/This film/)).toBeInTheDocument();
    expect(within(section).queryByRole("button", { name: /Toy Story 2$/ })).toBeNull();

    fireEvent.click(within(section).getByRole("button", { name: /Toy Story 3$/ }));
    expect(props.onSelectItem).toHaveBeenCalledWith(expect.objectContaining({ imdbId: "tt0435761", type: "movie" }));
  });

  it("saves the franchise as a new list, in release order, suffixed when the name is taken", async () => {
    getLists.mockResolvedValue({
      lists: [{ id: "l1", name: "Toy Story Collection", kind: "custom" }],
    } as Awaited<ReturnType<typeof api.getLists>>);
    vi.mocked(api.createList).mockResolvedValue({ list: { id: "l2", name: "Toy Story Collection (2)" } } as never);
    vi.mocked(api.addToListBulk).mockResolvedValue({ added: [] });
    const props = renderFranchise();

    fireEvent.click(await screen.findByRole("button", { name: "Save franchise as list" }));

    await waitFor(() => expect(api.addToListBulk).toHaveBeenCalled());
    expect(api.createList).toHaveBeenCalledWith("Toy Story Collection (2)");
    expect(api.addToListBulk).toHaveBeenCalledWith("l2", [
      { type: "movie", imdbId: "tt0114709", title: "Toy Story" },
      { type: "movie", imdbId: "tt0120363", title: "Toy Story 2" },
      { type: "movie", imdbId: "tt0435761", title: "Toy Story 3" },
    ]);
    await waitFor(() =>
      expect(props.onShowToast).toHaveBeenCalledWith(
        "Saved 3 films to Toy Story Collection (2)",
        "success",
        expect.objectContaining({ action: expect.objectContaining({ label: "Open list" }) })
      )
    );
  });

  it("asks for a franchise the bundle left out", async () => {
    vi.mocked(api.getCollectionFor).mockResolvedValue({ collection: FRANCHISE });
    renderFranchise({ detail: { ...FULL_DETAIL, collectionPending: true } });

    expect(await screen.findByText("Part of Toy Story Collection")).toBeInTheDocument();
    expect(api.getCollectionFor).toHaveBeenCalledWith("tt0120363", expect.any(AbortSignal));
  });

  it("draws nothing for a film in no franchise", () => {
    renderFranchise({ detail: FULL_DETAIL });
    expect(screen.queryByTestId("collection-section")).toBeNull();
  });

  it("draws nothing for a series even with a franchise", () => {
    renderFranchise({ item: SERIES });
    expect(screen.queryByTestId("collection-section")).toBeNull();
  });
});

describe("franchiseListName", () => {
  it("keeps a free name and numbers a taken one", async () => {
    const { franchiseListName } = await import("./CollectionSection");
    expect(franchiseListName("Alien Collection", ["Watchlist"])).toBe("Alien Collection");
    expect(franchiseListName("Alien Collection", ["alien collection", "Alien Collection (2)"])).toBe("Alien Collection (3)");
  });
});

// #1295: what the command palette offers before anything is typed.
describe("DetailPanel recent titles", () => {
  it("records each title it shows, hops included, newest first", () => {
    const { rerender, props } = renderPanel();
    rerender(<DetailPanel {...props} item={SERIES} />);

    expect(loadRecentTitles().map((t) => t.name)).toEqual(["Severance", "Solaris"]);
    expect(loadRecentTitles()[1]).toEqual({ imdbId: "tt-solaris", type: "movie", name: "Solaris", year: 1972, poster: null });
  });

  it("waits for a pasted link's real name rather than recording the bare id", () => {
    const placeholder = { ...MOVIE, name: MOVIE.imdbId, year: null };
    const { rerender, props } = renderPanel({ item: placeholder });
    expect(loadRecentTitles()).toEqual([]);

    rerender(<DetailPanel {...props} item={MOVIE} />);
    expect(loadRecentTitles().map((t) => t.name)).toEqual(["Solaris"]);
  });
});
