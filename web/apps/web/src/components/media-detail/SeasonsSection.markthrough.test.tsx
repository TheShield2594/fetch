/**
 * "Mark this and all previous watched" (#1307): catching up on a show from one
 * episode row, across earlier seasons, with an Undo that takes back only what
 * it added.
 */
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { OfflineWriteQueuedError } from "../../api";
import type { ShowToastOptions } from "../../hooks/useToast";
import { SeasonsSection } from "./SeasonsSection";

const getWatchedEpisodes = vi.fn();
const getSeasonEpisodes = vi.fn();
const markSeasonWatched = vi.fn();
const unmarkEpisodeWatched = vi.fn();

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getWatchedEpisodes: (...args: unknown[]) => getWatchedEpisodes(...args),
      getSeasonEpisodes: (...args: unknown[]) => getSeasonEpisodes(...args),
      markSeasonWatched: (...args: unknown[]) => markSeasonWatched(...args),
      unmarkEpisodeWatched: (...args: unknown[]) => unmarkEpisodeWatched(...args),
      getTitleRatings: async () => ({ ratings: [] }),
    },
  };
});

const SEASONS = [
  { seasonNumber: 1, name: "Season 1", episodeCount: 3, airYear: 2020, poster: null },
  { seasonNumber: 2, name: "Season 2", episodeCount: 4, airYear: 2021, poster: null },
];

const EPISODES: Record<number, { episodeNumber: number; name: string; airDate: string | null }[]> = {
  1: [
    { episodeNumber: 1, name: "Pilot", airDate: "2020-01-01" },
    { episodeNumber: 2, name: "Second", airDate: "2020-01-08" },
    { episodeNumber: 3, name: "Third", airDate: "2020-01-15" },
  ],
  2: [
    { episodeNumber: 1, name: "Return", airDate: "2021-01-01" },
    { episodeNumber: 2, name: "Middle", airDate: "2021-01-08" },
    { episodeNumber: 3, name: "Turn", airDate: "2021-01-15" },
    { episodeNumber: 4, name: "Coming Soon", airDate: "2999-01-01" },
  ],
};

const toggle = (name: string) => screen.getByRole("button", { name: new RegExp(`^(Mark|Unmark) ${name} watched$`) });

function undoFrom(onToast: ReturnType<typeof vi.fn>): () => void {
  const options = onToast.mock.lastCall?.[2] as ShowToastOptions | undefined;
  if (!options?.action) throw new Error("the toast carried no action");
  expect(options.action.label).toBe("Undo");
  return options.action.onAction;
}

/** Opens season 2 (season 1, in progress, opens on its own) and one of its rows' menu. */
async function openMenuOn(user: ReturnType<typeof userEvent.setup>, episode: string) {
  await screen.findByRole("button", { name: /^(Mark|Unmark) Pilot watched$/ });
  await user.click(screen.getByRole("button", { name: /Expand Season 2/ }));
  await user.click(await screen.findByRole("button", { name: `More for ${episode}` }));
}

beforeEach(() => {
  getWatchedEpisodes.mockReset().mockResolvedValue({ episodes: [{ season: 1, episode: 2, plays: 1 }] });
  getSeasonEpisodes.mockReset().mockImplementation(async (_id: string, season: number) => ({ episodes: EPISODES[season] ?? [] }));
  markSeasonWatched.mockReset().mockImplementation(async (_id: string, _season: number, episodes: number[]) => ({
    marked: episodes.length,
    total: episodes.length,
    markedEpisodes: episodes,
  }));
  unmarkEpisodeWatched.mockReset().mockResolvedValue({ removed: [] });
});

describe("Mark this and all previous watched", () => {
  it("marks every unwatched episode up to S2E3, leaves watched ones alone, and Undo takes back only those", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    const onWatched = vi.fn();
    render(<SeasonsSection imdbId="tt-show" seasons={SEASONS} loading={false} onToast={onToast} onWatched={onWatched} />);

    await openMenuOn(user, "Turn");
    await user.click(screen.getByRole("button", { name: "Mark this and all previous watched" }));

    await waitFor(() => expect(onToast).toHaveBeenCalledWith("Marked 5 episodes watched", "success", expect.anything()));
    expect(markSeasonWatched.mock.calls.map(([id, season, episodes, when]) => [id, season, episodes, (when as { dateUnknown: boolean }).dateUnknown])).toEqual([
      ["tt-show", 1, [1, 3], false],
      ["tt-show", 2, [1, 2, 3], false],
    ]);
    for (const name of ["Return", "Middle", "Turn"]) {
      expect(toggle(name)).toHaveAttribute("aria-pressed", "true");
    }
    // Season 1 is closed now (one season open at a time); its header counts.
    expect(screen.getByRole("button", { name: "Expand Season 1, 3 of 3 episodes watched" })).toBeInTheDocument();
    // Unaired, so not marked.
    expect(toggle("Coming Soon")).toHaveAttribute("aria-pressed", "false");
    expect(onWatched).toHaveBeenCalled();

    await act(async () => undoFrom(onToast)());

    expect(unmarkEpisodeWatched.mock.calls).toEqual([
      ["tt-show", 1, 1],
      ["tt-show", 1, 3],
      ["tt-show", 2, 1],
      ["tt-show", 2, 2],
      ["tt-show", 2, 3],
    ]);
    await waitFor(() => expect(toggle("Turn")).toHaveAttribute("aria-pressed", "false"));
    for (const name of ["Return", "Middle"]) {
      expect(toggle(name)).toHaveAttribute("aria-pressed", "false");
    }
    // Season 1's second episode was watched before the action, so it stays.
    expect(screen.getByRole("button", { name: "Expand Season 1, 1 of 3 episodes watched" })).toBeInTheDocument();
  });

  it("counts what the server says it added, and undoes only that", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    // Season 1's third episode was watched elsewhere in the meantime.
    markSeasonWatched.mockImplementation(async (_id: string, season: number, episodes: number[]) => {
      const added = season === 1 ? episodes.filter((n) => n !== 3) : episodes;
      return { marked: added.length, total: episodes.length, markedEpisodes: added };
    });
    render(<SeasonsSection imdbId="tt-show" seasons={SEASONS} loading={false} onToast={onToast} />);

    await openMenuOn(user, "Middle");
    await user.click(screen.getByRole("button", { name: "Mark this and all previous watched" }));

    await waitFor(() => expect(onToast).toHaveBeenCalledWith("Marked 3 episodes watched", "success", expect.anything()));
    await act(async () => undoFrom(onToast)());
    expect(unmarkEpisodeWatched.mock.calls).toEqual([
      ["tt-show", 1, 1],
      ["tt-show", 2, 1],
      ["tt-show", 2, 2],
    ]);
  });

  it("loads a season it hasn't shown yet before marking it", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    const seasons = [...SEASONS, { seasonNumber: 3, name: "Season 3", episodeCount: 1, airYear: 2022, poster: null }];
    EPISODES[3] = [{ episodeNumber: 1, name: "Finale", airDate: "2022-01-01" }];
    render(<SeasonsSection imdbId="tt-show" seasons={seasons} loading={false} onToast={onToast} />);

    await screen.findByRole("button", { name: /^(Mark|Unmark) Pilot watched$/ });
    await user.click(screen.getByRole("button", { name: /Expand Season 3/ }));
    await user.click(await screen.findByRole("button", { name: "More for Finale" }));
    await user.click(screen.getByRole("button", { name: "Mark this and all previous watched" }));

    await waitFor(() => expect(onToast).toHaveBeenCalledWith("Marked 6 episodes watched", "success", expect.anything()));
    expect(getSeasonEpisodes).toHaveBeenCalledWith("tt-show", 2);
    expect(markSeasonWatched.mock.calls.map(([, season, episodes]) => [season, episodes])).toEqual([
      [1, [1, 3]],
      [2, [1, 2, 3]],
      [3, [1]],
    ]);
    delete EPISODES[3];
  });

  it("isn't offered on the first episode, or on one already watched", async () => {
    render(<SeasonsSection imdbId="tt-show" seasons={SEASONS} loading={false} />);

    const pilotRow = (await screen.findByRole("button", { name: /^(Mark|Unmark) Pilot watched$/ })).closest(".list-row") as HTMLElement;
    expect(within(pilotRow).queryByRole("button", { name: /^More for/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "More for Second" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "More for Third" })).toBeInTheDocument();
  });

  it("ticks optimistically with no Undo when the writes are queued offline", async () => {
    const user = userEvent.setup();
    const onToast = vi.fn();
    markSeasonWatched.mockRejectedValue(new OfflineWriteQueuedError());
    render(<SeasonsSection imdbId="tt-show" seasons={SEASONS} loading={false} onToast={onToast} />);

    await openMenuOn(user, "Turn");
    await user.click(screen.getByRole("button", { name: "Mark this and all previous watched" }));

    await waitFor(() => expect(toggle("Turn")).toHaveAttribute("aria-pressed", "true"));
    expect(screen.getByRole("button", { name: "Expand Season 1, 3 of 3 episodes watched" })).toBeInTheDocument();
    expect(onToast).toHaveBeenCalledTimes(1);
    expect(onToast.mock.lastCall?.[1]).toBe("info");
    expect(onToast.mock.lastCall?.[2]).toBeUndefined();
  });
});
