import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { setAskWatchDate } from "../utils/watchDatePreference";
import type { SeriesProgress } from "../api";
import { ToastProvider } from "./useToast";
import { resetDataCacheForTests } from "../utils/dataCache";
import { useMarkNextEpisode } from "./useMarkNextEpisode";

/*
 * "Mark the next episode", as Up next's cards do it (#511).
 *
 * A toast naming the episode, with an Undo that takes it back off — not a
 * button that holds "Marked" for 1.2 seconds and reloads behind a timer of its
 * own. And it must not refetch for a page that has gone, whose answer would
 * land in the cache under whichever profile is current by then.
 *
 * These ran against Discover's pick-up strip until that strip went (Up next
 * is the Shelf's alone). The harness below is that strip's wiring: a card's
 * button, the hook's dialog, and a refetch of the progress on a change.
 */

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getSeriesProgress: vi.fn(),
      getWatchHistory: vi.fn(),
      getWatchedTitles: vi.fn(async () => ({ movies: [], series: [] })),
      getCheckin: vi.fn(),
      getNowPlaying: vi.fn(),
      getTrending: vi.fn(),
      getLists: vi.fn(async () => ({ lists: [] })),
      getListItems: vi.fn(async () => ({ items: [] })),
      getRecommendationsFor: vi.fn(async () => ({ metas: [] })),
      unmarkEpisodeWatched: vi.fn(async () => undefined),
      getAiConfig: vi.fn(),
      getAiRecommendations: vi.fn(),
      getCalendar: vi.fn(),
      endCheckin: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
    },
  };
});

const { api, runtimeConfig } = await import("../api");
const getSeriesProgress = vi.mocked(api.getSeriesProgress);
const markNextEpisodeWatched = vi.mocked(api.markNextEpisodeWatched);

const severance: SeriesProgress = {
  imdbId: "tt11280740",
  name: "Severance",
  lastSeason: 1,
  lastEpisode: 3,
  nextSeason: 1,
  nextEpisode: 4,
};

function Harness() {
  const refetch = () => api.getSeriesProgress();
  const { markNext, isMarking, markDialog } = useMarkNextEpisode(refetch);
  return (
    <>
      <button
        type="button"
        onClick={() => markNext(severance)}
        disabled={isMarking(severance.imdbId)}
      >
        Mark S1:E4 of Severance watched
      </button>
      {markDialog}
    </>
  );
}

const renderDiscover = () =>
  render(
    <ToastProvider>
      <Harness />
    </ToastProvider>
  );

beforeEach(() => {
  resetDataCacheForTests();
  runtimeConfig.setProfileId("first-profile");
  getSeriesProgress.mockResolvedValue([severance]);
  vi.mocked(api.getWatchHistory).mockResolvedValue([]);
  vi.mocked(api.getCheckin).mockResolvedValue({ checkin: null } as never);
  vi.mocked(api.getNowPlaying).mockResolvedValue({ sessions: [] } as never);
  vi.mocked(api.getTrending).mockResolvedValue({ metas: [] } as never);
  vi.mocked(api.getCalendar).mockResolvedValue({ calendar: [] } as never);
  vi.mocked(api.getAiConfig).mockResolvedValue({ configured: false, lastGeneratedAt: null } as never);
  markNextEpisodeWatched.mockResolvedValue({ season: 1, episode: 4 } as never);
});

const markButton = () => screen.findByRole("button", { name: "Mark S1:E4 of Severance watched" });

/** The card's button, then "Just now" in the dialog it opens. */
const markNow = async (user: ReturnType<typeof userEvent.setup>) => {
  await user.click(await markButton());
  await user.click(await screen.findByRole("button", { name: "Just now" }));
};

describe("useMarkNextEpisode", () => {
  it("asks when it was watched before marking anything", async () => {
    const user = userEvent.setup();
    renderDiscover();

    await user.click(await markButton());

    expect(await screen.findByRole("heading", { name: "When did you watch S1 E4?" })).toBeInTheDocument();
    // One dialog everywhere: logging only, with the common answer focused.
    expect(screen.queryByRole("button", { name: /Watching now/ })).toBeNull();
    expect(screen.getByRole("button", { name: "Just now" })).toHaveFocus();
    expect(markNextEpisodeWatched).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: /Unknown date/ }));
    // The mark goes out after a lazy import, which can outlast the click.
    await waitFor(() =>
      expect(markNextEpisodeWatched).toHaveBeenCalledWith("tt11280740", { watchedAt: expect.any(String), dateUnknown: true })
    );
  });

  it("marks the next episode with a toast naming it, and refetches", async () => {
    const user = userEvent.setup();
    renderDiscover();
    const before = getSeriesProgress.mock.calls.length;

    await markNow(user);

    expect(markNextEpisodeWatched).toHaveBeenCalledWith("tt11280740", { watchedAt: expect.any(String) });
    expect(await screen.findByText("Marked S1 E4 of Severance")).toBeInTheDocument();
    expect(getSeriesProgress.mock.calls.length).toBeGreaterThan(before);
  });

  it("takes exactly that episode back off when Undo is pressed", async () => {
    const user = userEvent.setup();
    renderDiscover();
    await markNow(user);

    await user.click(await screen.findByRole("button", { name: "Undo" }));

    expect(api.unmarkEpisodeWatched).toHaveBeenCalledWith("tt11280740", 1, 4);
  });

  it("names and undoes the episode the server marked, not the card's guess", async () => {
    // Another device moved the show on: the card still says E4, the server marked E5.
    markNextEpisodeWatched.mockResolvedValue({ season: 1, episode: 5 } as never);
    const user = userEvent.setup();
    renderDiscover();
    await markNow(user);

    expect(await screen.findByText("Marked S1 E5 of Severance")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Undo" }));
    expect(api.unmarkEpisodeWatched).toHaveBeenCalledWith("tt11280740", 1, 5);
  });

  it("offers no Undo when an older API doesn't say which episode it marked", async () => {
    markNextEpisodeWatched.mockResolvedValue(undefined as never);
    const user = userEvent.setup();
    renderDiscover();
    await markNow(user);

    expect(await screen.findByText("Marked the next episode of Severance")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Undo" })).toBeNull();
  });

  it("refuses an Undo once a different profile is active", async () => {
    const user = userEvent.setup();
    renderDiscover();
    await markNow(user);
    await screen.findByText("Marked S1 E4 of Severance");
    vi.mocked(api.unmarkEpisodeWatched).mockClear();

    act(() => runtimeConfig.setProfileId("second-profile"));
    await user.click(screen.getByRole("button", { name: "Undo" }));

    expect(api.unmarkEpisodeWatched).not.toHaveBeenCalled();
    expect(await screen.findByText(/was marked on another profile/)).toBeInTheDocument();
  });

  it("does not refetch when the mark lands after the page is gone", async () => {
    let finishMark: () => void = () => {};
    markNextEpisodeWatched.mockImplementation(
      () => new Promise((resolve) => { finishMark = () => resolve(undefined as never); })
    );

    const { unmount } = renderDiscover();
    const user = userEvent.setup();
    await markNow(user);

    const beforeUnmount = getSeriesProgress.mock.calls.length;
    unmount();
    await act(async () => { finishMark(); });

    expect(getSeriesProgress).toHaveBeenCalledTimes(beforeUnmount);
  });

  it("does not refetch after the page is gone when the mark itself fails", async () => {
    let failMark: (error: Error) => void = () => {};
    markNextEpisodeWatched.mockImplementation(
      () => new Promise((_, reject) => { failMark = reject; })
    );

    const { unmount } = renderDiscover();
    const user = userEvent.setup();
    await markNow(user);

    const beforeUnmount = getSeriesProgress.mock.calls.length;
    unmount();
    await act(async () => {
      failMark(new Error("already fully watched"));
    });

    expect(getSeriesProgress).toHaveBeenCalledTimes(beforeUnmount);
  });
});

// #1213
describe("useMarkNextEpisode with the dialog skipped", () => {
  beforeEach(() => setAskWatchDate(false));
  afterEach(() => setAskWatchDate(true));

  it("marks the episode just now without asking, with Undo and Change date", async () => {
    const user = userEvent.setup();
    renderDiscover();

    await user.click(await markButton());

    expect(markNextEpisodeWatched).toHaveBeenCalledWith("tt11280740", { watchedAt: expect.any(String) });
    expect(screen.queryByRole("heading", { name: /When did you watch/ })).toBeNull();
    expect(await screen.findByText("Marked S1 E4 of Severance")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Undo" })).toBeInTheDocument();

    // Change date takes the mark back and asks about the same episode.
    await user.click(screen.getByRole("button", { name: "Change date" }));
    expect(api.unmarkEpisodeWatched).toHaveBeenCalledWith("tt11280740", 1, 4);
    expect(await screen.findByRole("heading", { name: "When did you watch S1 E4?" })).toBeInTheDocument();
  });
});
