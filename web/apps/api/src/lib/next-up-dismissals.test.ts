import { describe, expect, it } from "vitest";
import { decodeNextUpDismissal, dismissalHides, nextUpDismissalsFromTvSettings } from "./next-up-dismissals.js";

const US = "\u001f";
const encoded = (id: string, seed: [number, number], offer: [number, number], at = 1, aired = "1") =>
  [id, seed[0], seed[1], offer[0], offer[1], aired, at, "Title"].join(US);

describe("next up dismissals from the TV", () => {
  it("decodes the current encoding and the legacy keys", () => {
    expect(decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5], 9))).toEqual({
      contentId: "tt1",
      seedSeason: 1,
      seedEpisode: 4,
      season: 1,
      episode: 5,
      hadAired: true,
      dismissedAtMs: 9,
    });
    expect(decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5], 9, "0"))?.hadAired).toBe(false);
    expect(decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5], 9, ""))?.hadAired).toBeNull();
    expect(decodeNextUpDismissal("tt2|3|4")).toMatchObject({ contentId: "tt2", seedSeason: null, season: null });
    expect(decodeNextUpDismissal("  ")).toBeNull();
  });

  it("hides the show until the seed moves on or a later episode is offered", () => {
    const dismissal = decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5]))!;
    expect(dismissalHides(dismissal, { seedSeason: 1, seedEpisode: 4, season: 1, episode: 5 })).toBe(true);
    expect(dismissalHides(dismissal, { seedSeason: 1, seedEpisode: 5, season: 1, episode: 6 })).toBe(false);
    expect(dismissalHides(dismissal, { seedSeason: 1, seedEpisode: 3, season: 2, episode: 1 })).toBe(false);
    // An older seed (stale history) doesn't bring it back.
    expect(dismissalHides(dismissal, { seedSeason: 1, seedEpisode: 2, season: 1, episode: 3 })).toBe(true);
  });

  it("brings back a dismissed unaired episode once that same episode has aired", () => {
    const dismissal = decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5], 1, "0"))!;
    const offer = { seedSeason: 1, seedEpisode: 4, season: 1, episode: 5 };
    expect(dismissalHides(dismissal, { ...offer, hasAired: true })).toBe(false);
    expect(dismissalHides(dismissal, { ...offer, hasAired: false })).toBe(true);
    // Not known: it stays hidden.
    expect(dismissalHides(dismissal, { ...offer, hasAired: null })).toBe(true);
    // An episode that had aired when dismissed doesn't come back for airing.
    const aired = decodeNextUpDismissal(encoded("tt1", [1, 4], [1, 5]))!;
    expect(dismissalHides(aired, { ...offer, hasAired: true })).toBe(true);
  });

  it("hides by id alone for a legacy key", () => {
    const legacy = decodeNextUpDismissal("tt2")!;
    expect(dismissalHides(legacy, { seedSeason: 9, seedEpisode: 9, season: 9, episode: 10 })).toBe(true);
  });

  it("reads the TV settings document, keeping the newest entry per show", () => {
    const byId = nextUpDismissalsFromTvSettings({
      features: {
        trakt_settings: {
          dismissed_next_up_keys: {
            type: "string_set",
            value: [encoded("tt1", [1, 1], [1, 2], 5), encoded("tt1", [2, 1], [2, 2], 7), 42],
          },
        },
      },
    });
    expect(byId.get("tt1")).toMatchObject({ seedSeason: 2, dismissedAtMs: 7 });
    expect(nextUpDismissalsFromTvSettings(null).size).toBe(0);
    expect(nextUpDismissalsFromTvSettings({ features: {} }).size).toBe(0);
  });
});
