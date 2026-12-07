/**
 * #1092: ticking the last unwatched episode of a season says so, and the
 * tick draws itself in.
 */
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { SeasonsSection } from "./SeasonsSection";

const getWatchedEpisodes = vi.fn();
const getSeasonEpisodes = vi.fn();
const markEpisodeWatched = vi.fn();
const unmarkEpisodeWatched = vi.fn();
const markSeasonWatched = vi.fn();

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getWatchedEpisodes: (...args: unknown[]) => getWatchedEpisodes(...args),
      getSeasonEpisodes: (...args: unknown[]) => getSeasonEpisodes(...args),
      markEpisodeWatched: (...args: unknown[]) => markEpisodeWatched(...args),
      unmarkEpisodeWatched: (...args: unknown[]) => unmarkEpisodeWatched(...args),
      markSeasonWatched: (...args: unknown[]) => markSeasonWatched(...args),
      getTitleRatings: async () => ({ ratings: [] }),
    },
  };
});

const episodes = (count: number) =>
  Array.from({ length: count }, (_, i) => ({
    episodeNumber: i + 1,
    name: `Episode ${i + 1}`,
    runtime: 50,
    airDate: "2022-02-18",
    still: null,
  }));

const SEASONS = [
  { seasonNumber: 1, name: "Season 1", episodeCount: 3, airYear: 2022, poster: null },
  { seasonNumber: 2, name: "Season 2", episodeCount: 3, airYear: 2023, poster: null },
];

const watched = (...keys: [number, number][]) => ({ episodes: keys.map(([season, episode]) => ({ season, episode })) });

async function mark(user: ReturnType<typeof userEvent.setup>, name: string) {
  await user.click(await screen.findByRole("button", { name: `Mark ${name} watched` }));
  await user.click(await screen.findByRole("button", { name: "Just now" }));
  await waitFor(() => expect(screen.getByRole("button", { name: `Unmark ${name} watched` })).toBeInTheDocument());
}

beforeEach(() => {
  vi.clearAllMocks();
  getSeasonEpisodes.mockResolvedValue({ episodes: episodes(3) });
  markEpisodeWatched.mockResolvedValue(undefined);
});

describe("SeasonsSection milestones", () => {
  it("says the season is complete when its last unwatched episode is marked", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    // Season 1 two-thirds watched; season 2 untouched, so the show isn't finished.
    getWatchedEpisodes.mockResolvedValue(watched([1, 1], [1, 2]));
    render(<SeasonsSection imdbId="tt1" showName="Severance" seasons={SEASONS} loading={false} onToast={onToast} />);

    await mark(user, "Episode 3");

    expect(onToast).toHaveBeenCalledWith("Season 1 complete", "success");
    expect(onToast).toHaveBeenCalledTimes(1);
  });

  it("says nothing for an episode in the middle of a season", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    getWatchedEpisodes.mockResolvedValue(watched([1, 1]));
    render(<SeasonsSection imdbId="tt1" showName="Severance" seasons={SEASONS} loading={false} onToast={onToast} />);

    await mark(user, "Episode 2");

    expect(onToast).not.toHaveBeenCalled();
  });

  it("says the show is finished, instead, when every aired season now is", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    getWatchedEpisodes.mockResolvedValue(watched([1, 1], [1, 2], [1, 3], [2, 1], [2, 2]));
    render(<SeasonsSection imdbId="tt1" showName="Severance" seasons={SEASONS} loading={false} onToast={onToast} />);

    await mark(user, "Episode 3");

    expect(onToast).toHaveBeenCalledWith("You've finished Severance", "success");
    expect(onToast).toHaveBeenCalledTimes(1);
  });

  it("draws the check for a tick made here, and not for one that arrived ticked", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue(watched([1, 1]));
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} />);

    const loaded = await screen.findByRole("button", { name: "Unmark Episode 1 watched" });
    expect(loaded.querySelector("path")).not.toHaveClass("check-draw");

    await mark(user, "Episode 2");
    expect(screen.getByRole("button", { name: "Unmark Episode 2 watched" }).querySelector("path")).toHaveClass("check-draw");
  });

  it("takes the check away at once when an episode is unmarked", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue(watched([1, 1]));
    unmarkEpisodeWatched.mockResolvedValue({ removed: [] });
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} />);

    await user.click(await screen.findByRole("button", { name: "Unmark Episode 1 watched" }));

    const circle = await screen.findByRole("button", { name: "Mark Episode 1 watched" });
    expect(circle.querySelector("svg")).toBeNull();
  });
});
