import { describe, expect, it } from "vitest";
import type { ListItemWithMeta } from "../api";
import { libraryMatches } from "./libraryMatches";

const item = (name: string | null, imdbId: string, listId = "watchlist", title: string | null = null): ListItemWithMeta => ({
  listId,
  type: "movie",
  imdbId,
  addedAt: "2026-01-01T00:00:00Z",
  title,
  metadata: name === null ? null : { name, poster: `/${imdbId}.jpg`, year: 2016, genres: ["Drama"], rating: 7.9 },
});

describe("libraryMatches", () => {
  it("matches a prefix, whatever its case, as a title the palette can open", () => {
    expect(libraryMatches([item("Arrival", "tt1"), item("Dune", "tt2")], "ARR")).toEqual([
      {
        imdbId: "tt1",
        type: "movie",
        name: "Arrival",
        year: 2016,
        poster: "/tt1.jpg",
        description: null,
        genres: ["Drama"],
        rating: 7.9,
        inWatchlist: false,
        lists: ["watchlist"],
      },
    ]);
  });

  it("puts a match at the start of a word ahead of one inside a word", () => {
    const items = [item("Starring", "tt1"), item("Ring of Fire", "tt2"), item("The Ring", "tt3")];
    expect(libraryMatches(items, "ring").map((r) => r.name)).toEqual(["Ring of Fire", "The Ring", "Starring"]);
  });

  it("shows a title in two lists once, in both", () => {
    const matches = libraryMatches([item("Arrival", "tt1", "watchlist"), item("Arrival", "tt1", "favourites")], "arr");
    expect(matches).toHaveLength(1);
    expect(matches[0]?.lists).toEqual(["watchlist", "favourites"]);
  });

  it("falls back to the title captured on adding, before the metadata lands", () => {
    expect(libraryMatches([item(null, "tt1", "watchlist", "Arrival")], "arr").map((r) => r.name)).toEqual(["Arrival"]);
  });

  it("stops at the limit, and finds nothing for an empty query or library", () => {
    const items = ["A1", "A2", "A3", "A4", "A5"].map((name, i) => item(name, `tt${i}`));
    expect(libraryMatches(items, "a")).toHaveLength(4);
    expect(libraryMatches(items, "  ")).toEqual([]);
    expect(libraryMatches(undefined, "a")).toEqual([]);
  });
});
