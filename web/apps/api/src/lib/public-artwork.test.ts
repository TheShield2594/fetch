import { describe, expect, it } from "vitest";
import { publicArtworkUrl } from "./public-artwork.js";

describe("publicArtworkUrl", () => {
  it.each([
    "https://image.tmdb.org/t/p/w500/abc.jpg",
    "https://images.metahub.space/poster/small/tt0111161/img",
    "http://ia.media-imdb.com/images/M/x.jpg",
  ])("keeps a picture anyone can load: %s", (url) => {
    expect(publicArtworkUrl(url)).toBe(url);
  });

  it.each([
    "https://posters.example/KEY456/tt0111161.jpg",
    "https://image.tmdb.org.evil.example/a.jpg",
    "https://user:pass@image.tmdb.org/a.jpg",
    "https://image.tmdb.org/a.jpg?key=KEY456",
    "https://image.tmdb.org/a.jpg#KEY456",
    "https://image.tmdb.org:8443/a.jpg",
    "javascript:alert(1)",
    "not an address",
    `https://image.tmdb.org/${"a".repeat(3_000)}`,
    "",
    null,
    undefined,
  ])("drops anything else: %s", (url) => {
    expect(publicArtworkUrl(url)).toBeNull();
  });
});
