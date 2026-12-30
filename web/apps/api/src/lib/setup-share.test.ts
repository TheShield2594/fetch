import { describe, expect, it, vi } from "vitest";

vi.mock("./prisma.js", () => ({ prisma: {} }));

const {
  formatSetupCode,
  generateSetupCode,
  hashSetupCode,
  normalizeSetupCode,
  parseRemoteSnapshot,
  parseSetupLink,
} = await import("./setup-share.js");
const { isFetchProfileAddonUrl } = await import("@fetch/shared/home-folders");
const { isShareLinkPath } = await import("./share-keys.js");

describe("setup codes", () => {
  it("are twelve characters a person can read out", () => {
    for (let i = 0; i < 50; i++) expect(generateSetupCode()).toMatch(/^[A-HJKMNP-TV-Z2-9]{12}$/);
  });

  it("read the same however they are typed", () => {
    expect(formatSetupCode("ABCDEFGHJKMN")).toBe("ABCD-EFGH-JKMN");
    expect(normalizeSetupCode(" abcd efgh-jkmn ")).toBe("ABCDEFGHJKMN");
    expect(hashSetupCode("abcd-efgh-jkmn")).toBe(hashSetupCode("ABCDEFGHJKMN"));
  });

  it("are a public path only in the shape of one", () => {
    expect(isShareLinkPath("/shared/setups/ABCD-EFGH-JKMN")).toBe(true);
    expect(isShareLinkPath("/shared/setups/ABCD-EFGH-JKMN/x")).toBe(false);
    expect(isShareLinkPath("/shared/setups/ABCD-EFGH-JKMN/home-folders.json")).toBe(true);
    expect(isShareLinkPath("/shared/setups/ABCD-EFGH-JKMN/home-folders.json/x")).toBe(false);
    expect(isShareLinkPath("/setup-shares")).toBe(false);
  });
});

describe("parseSetupLink", () => {
  it("takes a bare code as this website's", () => {
    expect(parseSetupLink("abcd-efgh-jkmn")).toEqual({ code: "ABCDEFGHJKMN", apiBase: null });
  });

  it("finds the API from the link, or guesses /api on the website", () => {
    expect(
      parseSetupLink("https://fetch.example/shared/setup/ABCD-EFGH-JKMN?api=https%3A%2F%2Fapi.fetch.example%2F")
    ).toEqual({ code: "ABCDEFGHJKMN", apiBase: "https://api.fetch.example" });
    expect(parseSetupLink("https://fetch.example/shared/setup/ABCD-EFGH-JKMN")).toEqual({
      code: "ABCDEFGHJKMN",
      apiBase: "https://fetch.example/api",
    });
  });

  it("reads an API address with a long run of slashes without holding the event loop", () => {
    const started = performance.now();
    parseSetupLink(`https://fetch.example/shared/setup/ABCD-EFGH-JKMN?api=https://a.example/${"/".repeat(300_000)}x`);
    expect(performance.now() - started).toBeLessThan(1_000);
  });

  it("refuses anything else", () => {
    for (const raw of [
      "",
      "ABCD",
      "https://fetch.example/lists/ABCD-EFGH-JKMN",
      "ftp://fetch.example/shared/setup/ABCD-EFGH-JKMN",
      "https://fetch.example/shared/setup/ABCD-EFGH-JKMN?api=javascript%3Aalert(1)",
      "https://fetch.example/shared/setup/ABCD-EFGH-JKM0",
    ]) {
      expect(parseSetupLink(raw)).toBeNull();
    }
  });
});

describe("isFetchProfileAddonUrl", () => {
  it.each([
    "https://other.example/api/addon/stremio/abc123/manifest.json",
    "https://other.example/api/addon/stremio/abc123",
    "https://other.example/u/11111111-1111-4111-8111-111111111111/abc123/manifest.json",
    "https://other.example/p/11111111-1111-4111-8111-111111111111/manifest.json",
  ])("knows Fetch's own per-profile addon, on any install: %s", (url) => {
    expect(isFetchProfileAddonUrl(url)).toBe(true);
  });

  it("leaves other addons alone", () => {
    expect(isFetchProfileAddonUrl("https://torrentio.strem.fun/manifest.json")).toBe(false);
  });
});

describe("parseRemoteSnapshot", () => {
  it("keeps addons and settings, drops Fetch's own addon and anything not a manifest", () => {
    expect(
      parseRemoteSnapshot({
        label: "Sam",
        expiresAt: "2026-12-16T00:00:00.000Z",
        addons: [
          { name: "Cinemeta", manifestUrl: "https://v3-cinemeta.strem.io/manifest.json" },
          { name: "Theirs", manifestUrl: "https://x.example/addon/stremio/key/manifest.json" },
          { name: "Junk", manifestUrl: "https://x.example/page" },
        ],
        settings: { version: 1 },
      })
    ).toEqual({
      label: "Sam",
      expiresAt: "2026-12-16T00:00:00.000Z",
      addons: [{ name: "Cinemeta", manifestUrl: "https://v3-cinemeta.strem.io/manifest.json" }],
      settings: { version: 1 },
    });
  });

  it("refuses what isn't a share", () => {
    expect(parseRemoteSnapshot(null)).toBeNull();
    expect(parseRemoteSnapshot({ addons: "x" })).toBeNull();
    expect(parseRemoteSnapshot({ addons: [], settings: [1] })).toBeNull();
    expect(parseRemoteSnapshot({ addons: [{ name: 1 }] })).toBeNull();
  });
});
