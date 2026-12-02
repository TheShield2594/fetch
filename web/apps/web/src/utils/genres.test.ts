import { describe, expect, it } from "vitest";
import { canonicalGenreSet, canonicalGenres, mergeGenreCounts } from "./genres";

describe("one genre taxonomy", () => {
  it("says a show's paired genres in the film list's words", () => {
    expect(canonicalGenres("Sci-Fi & Fantasy")).toEqual(["Science Fiction", "Fantasy"]);
    expect(canonicalGenres("Action & Adventure")).toEqual(["Action", "Adventure"]);
    expect(canonicalGenres("Sci-Fi")).toEqual(["Science Fiction"]);
    expect(canonicalGenres("Drama")).toEqual(["Drama"]);
  });

  it("merges the two taxonomies' counts under one name", () => {
    expect(
      mergeGenreCounts([
        { genre: "Science Fiction", count: 4 },
        { genre: "Sci-Fi & Fantasy", count: 3 },
        { genre: "Drama", count: 5 },
      ]),
    ).toEqual([
      { genre: "Science Fiction", count: 7 },
      { genre: "Drama", count: 5 },
      { genre: "Fantasy", count: 3 },
    ]);
  });

  it("lists a title's genres once each", () => {
    expect(canonicalGenreSet(["Sci-Fi", "Science Fiction", "Drama"])).toEqual(["Science Fiction", "Drama"]);
  });
});
