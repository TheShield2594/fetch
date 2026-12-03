import { describe, expect, it } from "vitest";
import { canonicalGenres, storedGenreSpellings } from "./genres";

describe("storedGenreSpellings", () => {
  it("finds every spelling that counts as the genre", () => {
    expect(storedGenreSpellings("Science Fiction").sort()).toEqual(
      ["sci-fi", "sci-fi & fantasy", "science fiction", "science-fiction"].sort()
    );
    expect(storedGenreSpellings("Family").sort()).toEqual(["family", "kids"]);
    expect(storedGenreSpellings("Drama")).toEqual(["drama"]);
  });

  it("agrees with canonicalGenres for each spelling it gives", () => {
    for (const genre of ["Science Fiction", "Action", "Fantasy", "War", "Family"]) {
      for (const stored of storedGenreSpellings(genre)) {
        expect(canonicalGenres(stored).map((name) => name.toLowerCase())).toContain(genre.toLowerCase());
      }
    }
  });

  it("gives nothing for a blank genre", () => {
    expect(storedGenreSpellings("  ")).toEqual([]);
  });
});
