import { describe, expect, it } from "vitest";
import type { CalendarEntry } from "../api";
import { calendarEntryBadge, nextAiring } from "./calendarEntry";

function entry(overrides: Partial<CalendarEntry>): CalendarEntry {
  return {
    kind: "episode",
    seriesImdbId: "tt1",
    seriesName: "Show",
    poster: null,
    still: null,
    backdrop: null,
    season: 2,
    episode: 5,
    episodeName: null,
    airDate: "2026-11-28",
    airsAt: null,
    watched: false,
    overview: null,
    ...overrides,
  };
}

describe("calendarEntryBadge", () => {
  it("names a premiere", () => {
    expect(calendarEntryBadge(entry({ kind: "premiere", episode: 1 }))).toBe("Premiere");
  });

  it("names each finale", () => {
    expect(calendarEntryBadge(entry({ finale: "season" }))).toBe("Season finale");
    expect(calendarEntryBadge(entry({ finale: "series" }))).toBe("Series finale");
    expect(calendarEntryBadge(entry({ finale: "mid_season" }))).toBe("Mid-season finale");
  });

  it("puts a finale ahead of a premiere", () => {
    expect(calendarEntryBadge(entry({ kind: "premiere", episode: 1, finale: "series" }))).toBe("Series finale");
  });

  it("gives an ordinary episode, an API without finales and a film no badge", () => {
    expect(calendarEntryBadge(entry({ finale: null }))).toBeNull();
    expect(calendarEntryBadge(entry({}))).toBeNull();
    expect(calendarEntryBadge(entry({ kind: "movie", season: null, episode: null }))).toBeNull();
  });
});

describe("nextAiring", () => {
  const now = new Date(2026, 10, 28, 12);

  it("picks the soonest entry from today on that hasn't been watched", () => {
    const picked = nextAiring(
      [
        entry({ seriesName: "Yesterday", airDate: "2026-11-27" }),
        entry({ seriesName: "Seen", airDate: "2026-11-28", watched: true }),
        entry({ seriesName: "Later", airDate: "2026-12-02" }),
        entry({ seriesName: "Sooner", airDate: "2026-11-30" }),
      ],
      now
    );
    expect(picked?.seriesName).toBe("Sooner");
  });

  it("has nothing to offer when everything is past or watched", () => {
    expect(nextAiring([entry({ airDate: "2026-11-01" }), entry({ watched: true })], now)).toBeNull();
  });
});
