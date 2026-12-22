import { describe, expect, it } from "vitest";
import { scrubBreadcrumb, scrubEvent, scrubUrl } from "./sentryScrub";

describe("scrubUrl", () => {
  it.each([
    ["https://fetch.example/discover?title=series:tt0903747#cast", "https://fetch.example/discover"],
    ["https://fetch.example/shared/setup/abcdef", "https://fetch.example/shared/setup/REDACTED"],
    ["/invite/friend", "/invite/REDACTED"],
    ["/shared/list/3f2b/AbC", "/shared/list/REDACTED/REDACTED"],
    ["/person/1234", "/person/REDACTED"],
    ["/api/detail/series/tt0903747?x=1", "/api/detail/series/REDACTED"],
    ["https://fetch.example", "https://fetch.example"],
    ["/home-folders", "/home-folders"],
  ])("%s is sent as %s", (url, expected) => {
    expect(scrubUrl(url)).toBe(expected);
  });
});

it("masks a shared setup's code typed in small letters", () => {
  expect(scrubUrl("/api/shared/setups/abcd-efgh-jkmn")).toBe("/api/shared/setups/REDACTED");
});

describe("scrubBreadcrumb", () => {
  it("drops clicks and console lines, which can name a title", () => {
    expect(scrubBreadcrumb({ category: "ui.click", message: 'button[aria-label="Breaking Bad"]' })).toBeNull();
    expect(scrubBreadcrumb({ category: "console", message: "Breaking Bad" })).toBeNull();
  });

  it("keeps where the page went, by address only", () => {
    expect(
      scrubBreadcrumb({ category: "navigation", data: { from: "/lists?q=bad", to: "/discover?title=movie:tt0113277" } }),
    ).toEqual({ category: "navigation", data: { from: "/lists", to: "/discover" } });
    expect(
      scrubBreadcrumb({ category: "fetch", data: { url: "/api/search?q=heat", method: "GET", status_code: 500, extra: "x" } }),
    ).toEqual({ category: "fetch", data: { url: "/api/search", method: "GET", status_code: 500 } });
  });
});

describe("scrubEvent", () => {
  it("leaves no title, code or search anywhere in an event", () => {
    const event = scrubEvent({
      message: "Failed at https://fetch.example/discover?title=series:tt0903747",
      request: {
        url: "https://fetch.example/discover?title=series:tt0903747",
        headers: { Referer: "https://fetch.example/shared/setup/s3cret", "User-Agent": "Browser" },
      },
      exception: { values: [{ type: "Error", value: "GET /api/detail/series/tt0903747 failed for tt0903747, tmdb:1396" }] },
      extra: { path: "/detail/series/tt0903747?q=heat" },
      breadcrumbs: [
        { category: "ui.click", message: "tt0903747" },
        { category: "navigation", data: { from: "/", to: "/shared/setup/s3cret" } },
      ],
    });
    expect(JSON.stringify(event)).not.toMatch(/tt0903747|s3cret|heat|1396/);
    expect(event.request).toEqual({ url: "https://fetch.example/discover", headers: { "User-Agent": "Browser" } });
    expect(event.exception?.values?.[0]?.value).toBe("GET /api/detail/series/REDACTED failed for REDACTED, REDACTED");
    expect(event.breadcrumbs).toHaveLength(1);
  });

  it("leaves an event without a request alone", () => {
    expect(scrubEvent({ message: "boom" })).toEqual({ message: "boom" });
  });
});
