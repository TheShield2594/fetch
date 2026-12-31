import type { Event } from "@sentry/node";
import { describe, expect, it } from "vitest";
import { scrubSentryBreadcrumb, scrubSentryEvent } from "./sentry.js";

describe("scrubSentryEvent (#636)", () => {
  it("masks path secrets and the webhook token in the request URL", () => {
    const event: Event = {
      request: { url: "https://fetch.example/api/addon/stremio/s3cret/manifest.json?token=hook&x=1" },
    };
    expect(scrubSentryEvent(event).request?.url).toBe(
      "https://fetch.example/api/addon/stremio/REDACTED/manifest.json?token=REDACTED&x=1",
    );
  });

  it("masks the query string in each shape Sentry uses", () => {
    expect(scrubSentryEvent({ request: { query_string: "token=a&b=2" } }).request?.query_string).toBe(
      "token=REDACTED&b=2",
    );
    expect(scrubSentryEvent({ request: { query_string: { secret: "a", b: "2" } } }).request?.query_string).toEqual({
      secret: "REDACTED",
      b: "2",
    });
    expect(
      scrubSentryEvent({
        request: {
          query_string: [
            ["api_key", "a"],
            ["b", "2"],
          ],
        },
      }).request?.query_string,
    ).toEqual([
      ["api_key", "REDACTED"],
      ["b", "2"],
    ]);
  });

  it("drops auth and cookie headers and keeps the rest", () => {
    const event = scrubSentryEvent({
      request: {
        headers: {
          "x-profile-token": "t",
          "X-Target-Profile-Token": "t",
          "x-pairing-secret": "s",
          Authorization: "Bearer t",
          cookie: "s=1",
          "x-webhook-secret": "w",
          "x-fetch-session": "s",
          "x-fetch-stremio-profile-key": "k",
          "user-agent": "Stremio",
        },
        cookies: { s: "1" },
      },
    });
    expect(event.request?.headers).toEqual({ "user-agent": "Stremio" });
    expect(event.request?.cookies).toBeUndefined();
  });

  it("masks the transaction name and breadcrumb URLs", () => {
    const event = scrubSentryEvent({
      transaction: "GET /u/abc/k3y/manifest.json",
      breadcrumbs: [{ category: "http", data: { url: "/addon/stremio/s3cret/manifest.json" } }],
    });
    expect(event.transaction).toBe("GET /u/abc/REDACTED/manifest.json");
    expect(event.breadcrumbs?.[0]?.data?.["url"]).toBe("/addon/stremio/REDACTED/manifest.json");
  });

  it("leaves an event without a request alone", () => {
    expect(scrubSentryEvent({ message: "boom" })).toEqual({ message: "boom" });
  });

  it("takes out what was watched, and the request's body", () => {
    const event = scrubSentryEvent({
      request: {
        url: "https://fetch.example/detail/series/tt0903747?q=heat&page=2",
        query_string: "q=heat&page=2",
        data: { password: "hunter2" },
      },
      transaction: "GET /person/1234",
      exception: { values: [{ value: "No metadata for tt0903747 (tmdb:1396)" }] },
      breadcrumbs: [
        { category: "http", data: { url: "https://api.themoviedb.org/3/movie/603", "http.query": "?api_key=k3y" } },
      ],
    });
    expect(JSON.stringify(event)).not.toMatch(/tt0903747|heat|hunter2|1234|1396|603|k3y/);
    expect(event.request?.url).toBe("https://fetch.example/detail/series/REDACTED?q=REDACTED&page=2");
    expect(event.request?.query_string).toBe("q=REDACTED&page=2");
  });

  it("masks a lone breadcrumb", () => {
    expect(scrubSentryBreadcrumb({ data: { url: "/u/a/b?pin=1234" } }).data?.["url"]).toBe("/u/a/REDACTED");
  });

  it("masks a long run of slashes in linear time", () => {
    const message = "/".repeat(200_000);
    const started = performance.now();
    expect(scrubSentryBreadcrumb({ message }).message).toBe(message);
    expect(performance.now() - started).toBeLessThan(2_000);
  });

  it("keeps no query of a breadcrumb's address, in its message either", () => {
    const { data, message } = scrubSentryBreadcrumb({
      data: { url: "https://api.themoviedb.org/3/search/movie?api_key=k3y&language=en#top" },
      message: "GET https://api.themoviedb.org/3/search/movie?language=en failed",
    });
    expect(data?.["url"]).toBe("https://api.themoviedb.org/3/search/movie");
    expect(message).toBe("GET https://api.themoviedb.org/3/search/movie failed");
  });

  it("masks a search whose parameter name is percent-encoded", () => {
    const event = scrubSentryEvent({
      request: { url: "https://fetch.example/search?%71=heat", query_string: "%71=heat" },
      breadcrumbs: [{ data: { url: "/search?%71=heat" } }],
    });
    expect(JSON.stringify(event)).not.toContain("heat");
    expect(scrubSentryEvent({ request: { query_string: { "%71": "heat" } } }).request?.query_string).toEqual({ "%71": "REDACTED" });
  });
});
