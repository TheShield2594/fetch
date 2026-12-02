import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { CalendarEntry } from "../../api";
import { UpcomingTimeline } from "./UpcomingTimeline";

// A week from today, in local time: the timeline only shows what is still to
// come, so a fixed date stops these cases passing once it has gone by.
const inAWeek = (() => {
  const day = new Date();
  day.setDate(day.getDate() + 7);
  return `${day.getFullYear()}-${String(day.getMonth() + 1).padStart(2, "0")}-${String(day.getDate()).padStart(2, "0")}`;
})();

function episode(name: string, episodeNumber: number, overrides: Partial<CalendarEntry> = {}): CalendarEntry {
  return {
    kind: episodeNumber === 1 ? "premiere" : "episode",
    seriesImdbId: `tt-${name.toLowerCase()}`,
    seriesName: name,
    poster: null,
    still: null,
    backdrop: null,
    season: 2,
    episode: episodeNumber,
    episodeName: null,
    airDate: inAWeek,
    airsAt: null,
    watched: false,
    overview: null,
    ...overrides,
  };
}

describe("UpcomingTimeline", () => {
  it("badges a finale and says so in the card's name", () => {
    render(<UpcomingTimeline entries={[episode("Andor", 12, { finale: "season" })]} onOpen={vi.fn()} />);

    expect(screen.getByText("Season finale")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Andor, Season finale, S2 E12. Open details" })).toBeInTheDocument();
  });

  it("badges a premiere without saying it twice", () => {
    render(<UpcomingTimeline entries={[episode("Severance", 1)]} onOpen={vi.fn()} />);

    expect(screen.getByText("Premiere")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Severance, Season 2 premiere. Open details" })).toBeInTheDocument();
  });

  it("leaves an ordinary episode unbadged", () => {
    render(<UpcomingTimeline entries={[episode("Silo", 4)]} onOpen={vi.fn()} />);

    expect(screen.queryByText(/finale|^Premiere$/)).not.toBeInTheDocument();
  });
});
