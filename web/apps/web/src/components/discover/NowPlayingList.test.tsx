import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { ScrobbleSession } from "../../api";
import { NowPlayingList } from "./NowPlayingList";

/* #1110: each "Playing now" row opens the title it is playing. */

const session = (overrides: Partial<ScrobbleSession> = {}): ScrobbleSession => ({
  id: "s1",
  type: "episode",
  imdbId: "tt-episode",
  seriesImdbId: "tt0903747",
  season: 2,
  episode: 5,
  status: "playing",
  progress: 40,
  startedAt: "2026-09-21T00:00:00Z",
  updatedAt: "2026-09-21T00:10:00Z",
  name: "Breaking Bad",
  poster: null,
  ...overrides,
});

describe("NowPlayingList", () => {
  it("opens a row's session when it is clicked", () => {
    const onOpen = vi.fn();
    const film = session({ id: "s2", type: "movie", imdbId: "tt-arrival", seriesImdbId: null, season: null, episode: null, name: "Arrival", status: "paused" });
    render(<NowPlayingList sessions={[session(), film]} onOpen={onOpen} />);

    fireEvent.click(screen.getByRole("button", { name: "Open details for Breaking Bad, S2E5, playing" }));
    expect(onOpen).toHaveBeenCalledWith(expect.objectContaining({ id: "s1" }));

    fireEvent.click(screen.getByRole("button", { name: "Open details for Arrival, paused" }));
    expect(onOpen).toHaveBeenLastCalledWith(film);
  });

  it("puts each row in the tab order", () => {
    render(<NowPlayingList sessions={[session()]} onOpen={vi.fn()} />);

    const row = screen.getByRole("button", { name: /Open details for Breaking Bad/ });
    row.focus();
    expect(row).toHaveFocus();
  });
});
