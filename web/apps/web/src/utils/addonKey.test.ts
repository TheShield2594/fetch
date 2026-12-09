import { describe, expect, it } from "vitest";
import { looksLikePersonalKey } from "./addonKey";

describe("looksLikePersonalKey", () => {
  it.each([
    "https://v3-cinemeta.strem.io/manifest.json",
    "https://torrentio.strem.fun/manifest.json",
    "https://opensubtitles-v3.strem.io/manifest.json",
    "https://addon.example/stremio/v1/manifest.json",
  ])("passes a plain address: %s", (url) => {
    expect(looksLikePersonalKey(url)).toBe(false);
  });

  it.each([
    "https://torrentio.strem.fun/realdebrid=ABC123/manifest.json",
    "https://torrentio.strem.fun/providers=yts|sort=quality|alldebrid=xyz/manifest.json",
    "https://x.example/eyJhbGciOiJIUzI1NiJ9abcdef/manifest.json",
    "https://x.example/manifest.json?token=abc",
    "https://x.example/premiumize/manifest.json",
    "https://x.example/torbox/abc/manifest.json",
    "https://x.example/apikey/abc/manifest.json",
    "https://x.example/a1b2c3d4e5/manifest.json",
    "https://x.example/9f86d081/manifest.json",
    "https://user:pass@x.example/manifest.json",
    "https://x.example/%7B%22token%22%3A%22abc%22%7D/manifest.json",
    "not an address",
  ])("flags an address that may carry a key: %s", (url) => {
    expect(looksLikePersonalKey(url)).toBe(true);
  });
});
