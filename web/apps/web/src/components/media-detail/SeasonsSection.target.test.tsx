/**
 * A series opened at an episode (#1304): History's episode rows open the panel
 * with that season expanded and the episode in view and marked.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import { SeasonsSection } from "./SeasonsSection";
import { parseEpisodeParam } from "./episodeAddress";

const getWatchedEpisodes = vi.fn();
const getSeasonEpisodes = vi.fn();

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getWatchedEpisodes: (...args: unknown[]) => getWatchedEpisodes(...args),
      getSeasonEpisodes: (...args: unknown[]) => getSeasonEpisodes(...args),
      getTitleRatings: async () => ({ ratings: [] }),
    },
  };
});

const SEASONS = [1, 2, 3].map((n) => ({ seasonNumber: n, name: `Season ${n}`, episodeCount: 6, airYear: 2020 + n, poster: null }));

const episodesOf = (season: number) =>
  Array.from({ length: 6 }, (_, i) => ({
    episodeNumber: i + 1,
    name: `S${season} episode ${i + 1}`,
    runtime: 50,
    airDate: "2022-02-18",
    still: null,
    overview: null,
  }));

const scrollIntoView = vi.fn();

beforeEach(() => {
  // Season 3 is in progress, which is where the panel opens by itself.
  getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 3, episode: 1 }] });
  getSeasonEpisodes.mockImplementation(async (_id: string, season: number) => ({ episodes: episodesOf(season) }));
  Element.prototype.scrollIntoView = scrollIntoView;
});

afterEach(() => {
  scrollIntoView.mockReset();
  // @ts-expect-error -- jsdom has none; put it back as it was.
  delete Element.prototype.scrollIntoView;
});

const seasonButton = (n: number) => screen.getByRole("button", { name: new RegExp(`^(Expand|Collapse) Season ${n},`) });

describe("episode address", () => {
  it("reads season x episode, and nothing else", () => {
    expect(parseEpisodeParam("2x5")).toEqual({ season: 2, episode: 5 });
    expect(parseEpisodeParam("12x103")).toEqual({ season: 12, episode: 103 });
    for (const junk of ["", "2", "2x", "x5", "0x5", "2x0", "-1x5", "2x5x1", "2.5x1", " 2x5", "S2E5", null, undefined]) {
      expect(parseEpisodeParam(junk)).toBeNull();
    }
  });
});

describe("SeasonsSection opened at an episode", () => {
  it("expands that season instead of the one in progress, and marks the episode in view", async () => {
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} target={{ season: 2, episode: 5 }} />);

    const row = (await screen.findByText("S2 episode 5")).closest("[aria-current]");
    expect(row).toHaveAttribute("aria-current", "true");
    expect(seasonButton(2)).toHaveAttribute("aria-expanded", "true");
    await waitFor(() => expect(scrollIntoView).toHaveBeenCalledWith(expect.objectContaining({ block: "center" })));
    expect(scrollIntoView.mock.contexts.at(-1)).toBe(row);

    // The watched read landing afterwards doesn't move it to season 3.
    await waitFor(() => expect(getWatchedEpisodes).toHaveBeenCalled());
    expect(seasonButton(3)).toHaveAttribute("aria-expanded", "false");
    expect(screen.queryByText("S3 episode 1")).not.toBeInTheDocument();
    // Only the one row is marked.
    expect(document.querySelectorAll("[aria-current]")).toHaveLength(1);
  });

  it("opens as before for a season the show doesn't have", async () => {
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} target={{ season: 9, episode: 1 }} />);

    expect(await screen.findByText("S3 episode 1")).toBeInTheDocument();
    expect(seasonButton(3)).toHaveAttribute("aria-expanded", "true");
    expect(document.querySelector("[aria-current]")).toBeNull();
  });

  it("opens as before with no episode asked for", async () => {
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} />);

    expect(await screen.findByText("S3 episode 1")).toBeInTheDocument();
    expect(document.querySelector("[aria-current]")).toBeNull();
    expect(scrollIntoView).not.toHaveBeenCalled();
  });
});
