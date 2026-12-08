/**
 * Specials (#1308): TMDB's season 0, a "Specials" row after the last season
 * whose episodes tick like any others, with no count, ruler or season controls.
 */
import { beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { SeasonsSection } from "./SeasonsSection";
import { nextEpisodeUp } from "./detailPanelUtils";

const getWatchedEpisodes = vi.fn();
const getSeasonEpisodes = vi.fn();
const unmarkEpisodeWatched = vi.fn();

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getWatchedEpisodes: (...args: unknown[]) => getWatchedEpisodes(...args),
      getSeasonEpisodes: (...args: unknown[]) => getSeasonEpisodes(...args),
      unmarkEpisodeWatched: (...args: unknown[]) => unmarkEpisodeWatched(...args),
      getTitleRatings: async () => ({ ratings: [] }),
    },
  };
});

const SEASONS = [
  { seasonNumber: 1, name: "Season 1", episodeCount: 2, airYear: 2010, poster: null },
  { seasonNumber: 2, name: "Season 2", episodeCount: 2, airYear: 2011, poster: null },
];

beforeEach(() => {
  getWatchedEpisodes.mockReset();
  unmarkEpisodeWatched.mockReset().mockResolvedValue({ removed: [] });
  getSeasonEpisodes.mockReset().mockImplementation(async (_id: string, season: number) => ({
    episodes:
      season === 0
        ? [
            { episodeNumber: 1, name: "Christmas Special", airDate: "2010-12-25", still: null, runtime: 60 },
            { episodeNumber: 2, name: "Behind the Scenes", airDate: "2011-01-01", still: null, runtime: 30 },
          ]
        : [
            { episodeNumber: 1, name: `S${season} Pilot`, airDate: "2010-01-01", still: null, runtime: 50 },
            { episodeNumber: 2, name: `S${season} Finale`, airDate: "2010-01-08", still: null, runtime: 50 },
          ],
  }));
});

describe("Specials", () => {
  it("comes after the last season, and a synced season-0 play shows ticked", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 0, episode: 1, plays: 1 }] });
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} specials={{ episodeCount: 2 }} loading={false} />);

    const toggles = await screen.findAllByRole("button", { name: /^(Expand|Collapse) / });
    expect(toggles.map((b) => b.getAttribute("aria-label"))).toEqual([
      expect.stringMatching(/Season 1, 0 of 2/),
      expect.stringMatching(/Season 2, 0 of 2/),
      "Expand Specials",
    ]);
    // Nothing to count toward: it says how many there are.
    expect(screen.getByText("2 episodes")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Expand Specials" }));
    expect(getSeasonEpisodes).toHaveBeenCalledWith("tt1", 0);
    const tick = await screen.findByRole("button", { name: "Unmark Christmas Special watched" });
    expect(tick).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "Mark Behind the Scenes watched" })).toHaveAttribute("aria-pressed", "false");

    // No season controls on it.
    const group = tick.closest(".list-group") as HTMLElement;
    expect(within(group).queryByRole("button", { name: "Mark watched" })).toBeNull();
    expect(within(group).queryByRole("button", { name: /^Unmark Specials/ })).toBeNull();

    await user.click(tick);
    await waitFor(() => expect(unmarkEpisodeWatched).toHaveBeenCalledWith("tt1", 0, 1));
  });

  it("isn't drawn for a show without specials", async () => {
    getWatchedEpisodes.mockResolvedValue({ episodes: [] });
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} specials={null} loading={false} />);
    await screen.findAllByRole("button", { name: /Season 2/ });
    expect(screen.queryByText("Specials")).toBeNull();
  });

  it("never moves the next episode up: a special watched last is ignored", () => {
    // History newest first; the special is the latest play.
    const history = [{ season: 0, episode: 3 }, { season: 1, episode: 2 }];
    expect(nextEpisodeUp(history, SEASONS)).toEqual({ season: 2, episode: 1 });
    expect(nextEpisodeUp([{ season: 0, episode: 1 }], SEASONS)).toEqual({ season: 1, episode: 1 });
  });
});
