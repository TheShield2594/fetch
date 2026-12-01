/**
 * Unticking an episode deletes every play of it — a rewatch's date and its note
 * along with the first. It used to do that from a 20px circle with no way back;
 * now one play comes back from the toast's Undo, and more than one is asked
 * about first (#987).
 */
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ShowToastOptions } from "../../hooks/useToast";
import { SeasonsSection } from "./SeasonsSection";

const getWatchedEpisodes = vi.fn();
const unmarkEpisodeWatched = vi.fn();
const logWatch = vi.fn();

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getWatchedEpisodes: (...args: unknown[]) => getWatchedEpisodes(...args),
      unmarkEpisodeWatched: (...args: unknown[]) => unmarkEpisodeWatched(...args),
      logWatch: (...args: unknown[]) => logWatch(...args),
      getTitleRatings: async () => ({ ratings: [] }),
      getSeasonEpisodes: async () => ({
        episodes: [
          { episodeNumber: 1, name: "Good News About Hell", runtime: 57, airDate: "2022-02-18" },
          { episodeNumber: 2, name: "Half Loop", runtime: 53, airDate: "2022-02-18" },
        ],
      }),
    },
  };
});

const SEASONS = [{ seasonNumber: 1, name: "Season 1", episodeCount: 2, airYear: 2022, poster: null }];

const toggle = (name: string) => screen.getByRole("button", { name: new RegExp(`${name} watched$`) });

/** The Undo the last toast carried. */
function undoFrom(onToast: ReturnType<typeof vi.fn>): () => void {
  const options = onToast.mock.lastCall?.[2] as ShowToastOptions | undefined;
  const action = options?.action;
  if (!action) throw new Error("the toast carried no action");
  expect(action.label).toBe("Undo");
  return action.onAction;
}

beforeEach(() => {
  getWatchedEpisodes.mockReset();
  unmarkEpisodeWatched.mockReset();
  logWatch.mockReset().mockResolvedValue({ watchEvent: { id: "new" } });
});

describe("unticking an episode", () => {
  it("unticks one play at once, and puts it back with its date and note from Undo", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 1, episode: 1, plays: 1 }] });
    unmarkEpisodeWatched.mockResolvedValue({
      removed: [{ watchedAt: "2022-03-01T21:00:00.000Z", dateUnknown: false, plays: 1, note: "Unsettling." }],
    });
    const onToast = vi.fn();
    const onWatched = vi.fn();
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} onToast={onToast} onWatched={onWatched} />);

    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true"));
    await user.click(toggle("Good News About Hell"));

    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "false"));
    expect(unmarkEpisodeWatched).toHaveBeenCalledWith("tt1", 1, 1);
    expect(onToast).toHaveBeenLastCalledWith("Unmarked Good News About Hell", "info", expect.anything());

    await act(async () => undoFrom(onToast)());

    expect(logWatch).toHaveBeenCalledTimes(1);
    expect(logWatch).toHaveBeenCalledWith({
      type: "episode",
      imdbId: "tt1",
      seriesImdbId: "tt1",
      season: 1,
      episode: 1,
      watchedAt: "2022-03-01T21:00:00.000Z",
      dateUnknown: false,
      note: "Unsettling.",
    });
    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true"));
    // Once for the untick, once for the restore: the history beside it follows.
    expect(onWatched).toHaveBeenCalledTimes(2);
  });

  it("asks before removing more than one play, and restores each with its own count", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 1, episode: 1, plays: 3 }] });
    unmarkEpisodeWatched.mockResolvedValue({
      removed: [
        { watchedAt: "2022-02-18T21:00:00.000Z", dateUnknown: false, plays: 1, note: null },
        { watchedAt: "2024-01-05T20:00:00.000Z", dateUnknown: true, plays: 2, note: "Rewatch with Sam." },
      ],
    });
    const onToast = vi.fn();
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} onToast={onToast} />);

    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true"));
    await user.click(toggle("Good News About Hell"));

    // Asked, not done.
    const confirm = await screen.findByRole("alertdialog", { name: "Remove all 3 plays of Good News About Hell?" });
    expect(confirm).toHaveTextContent("Remove all 3 plays of this episode?");
    expect(unmarkEpisodeWatched).not.toHaveBeenCalled();

    // Cancel leaves it ticked.
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true");

    await user.click(toggle("Good News About Hell"));
    await user.click(await screen.findByRole("button", { name: /Remove all plays/ }));

    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "false"));
    expect(onToast).toHaveBeenLastCalledWith("Removed 3 plays of Good News About Hell", "info", expect.anything());

    await act(async () => undoFrom(onToast)());

    expect(logWatch).toHaveBeenCalledTimes(2);
    expect(logWatch).toHaveBeenNthCalledWith(1, expect.objectContaining({ watchedAt: "2022-02-18T21:00:00.000Z", note: null }));
    expect(logWatch.mock.calls[0]?.[0]).not.toHaveProperty("plays");
    expect(logWatch).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ watchedAt: "2024-01-05T20:00:00.000Z", dateUnknown: true, note: "Rewatch with Sam.", plays: 2 })
    );
    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true"));

    // Back to three plays, so the next untick asks again.
    await user.click(toggle("Good News About Hell"));
    expect(await screen.findByRole("alertdialog", { name: "Remove all 3 plays of Good News About Hell?" })).toBeInTheDocument();
  });

  it("says so when the Undo could not put the plays back", async () => {
    const user = userEvent.setup();
    getWatchedEpisodes.mockResolvedValue({ episodes: [{ season: 1, episode: 1 }] });
    unmarkEpisodeWatched.mockResolvedValue({
      removed: [{ watchedAt: "2022-03-01T21:00:00.000Z", dateUnknown: false, plays: 1, note: null }],
    });
    logWatch.mockRejectedValue(new Error("offline"));
    const onToast = vi.fn();
    const onError = vi.fn();
    render(<SeasonsSection imdbId="tt1" seasons={SEASONS} loading={false} onToast={onToast} onError={onError} />);

    await waitFor(() => expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "true"));
    await user.click(toggle("Good News About Hell"));
    await waitFor(() => expect(onToast).toHaveBeenCalled());

    getWatchedEpisodes.mockResolvedValue({ episodes: [] });
    await act(async () => undoFrom(onToast)());

    expect(onError).toHaveBeenCalledWith("Could not restore Good News About Hell");
    expect(toggle("Good News About Hell")).toHaveAttribute("aria-pressed", "false");
  });
});
