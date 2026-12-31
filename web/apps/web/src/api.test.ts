import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { api, ApiContractError, ApiError, invalidatedCachePrefixes, migrateLegacySession, OfflineWriteQueuedError, runtimeConfig } from "./api";
import { finishSsoSignIn } from "./api/sso";
import { readCache, resetDataCacheForTests, writeCache } from "./utils/dataCache";
import { first } from "./test/present";
import { cacheKeys, storageKeys } from "./utils/cacheKeys";
import { listMembersApi } from "./api/listMembers";
import { looseCacheKey } from "./test/cacheKeys";

type FetchMock = ReturnType<typeof vi.fn>;

const json = (body: unknown, init: ResponseInit = {}) =>
  new Response(JSON.stringify(body), {
    status: 200,
    headers: { "content-type": "application/json" },
    ...init,
  });

/** A 401 from the bearer-token middleware itself (RFC 6750). */
const unauthorized = (body: unknown = { error: "Unauthorized" }) =>
  new Response(JSON.stringify(body), {
    status: 401,
    headers: { "content-type": "application/json", "www-authenticate": 'Bearer realm="fetch"' },
  });

/** A route-level 401 — no WWW-Authenticate header. */
const routeError = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

let fetchMock: FetchMock;

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal("fetch", fetchMock);
  runtimeConfig.setSessionId("session-1");
});

afterEach(() => {
  vi.unstubAllGlobals();
  runtimeConfig.setLegacyBearer("");
  runtimeConfig.setLegacyApiToken("");
  window.localStorage.clear();
  window.sessionStorage.clear();
});

const lastRequestInit = () => first(fetchMock.mock.calls, "fetch call")[1] as RequestInit;
const lastHeaders = () => lastRequestInit().headers as Record<string, string>;

describe("request auth headers", () => {
  it("sends the session cookie, not a token, and marks itself as the website", async () => {
    fetchMock.mockResolvedValue(json({ lists: [] }));

    await api.getLists();

    expect(first(fetchMock.mock.calls, "fetch call")[0]).toBe(`${runtimeConfig.getApiBase()}/lists?fields=summary`);
    expect(lastRequestInit().credentials).toBe("include");
    expect(lastHeaders()).not.toHaveProperty("Authorization");
    expect(lastHeaders()["X-Fetch-Client"]).toBe("web");
    // The non-secret id the service worker partitions its cache by.
    expect(lastHeaders()["X-Fetch-Session"]).toBe("session-1");
  });

  it("sends a pre-cookie token as a bearer header only while it is waiting to move", async () => {
    runtimeConfig.setLegacyBearer("fs1_old");
    fetchMock.mockResolvedValue(json({ lists: [] }));

    await api.getLists();

    expect(lastHeaders().Authorization).toBe("Bearer fs1_old");
  });

  it("keeps no credential in localStorage", async () => {
    runtimeConfig.setProfileId("profile-1");
    fetchMock.mockResolvedValue(json({ lists: [] }));

    await api.getLists();

    expect(window.localStorage.getItem("fetch_token")).toBeNull();
    expect(window.localStorage.getItem("fetch_profile_token")).toBeNull();
  });

  it("sends the profile id, but no profile token, when a profile is selected", async () => {
    runtimeConfig.setProfileId("profile-1");
    fetchMock.mockResolvedValue(json({ lists: [] }));

    await api.getLists();

    expect(lastHeaders()["x-profile-id"]).toBe("profile-1");
    // The PIN capability is an HttpOnly cookie now.
    expect(lastHeaders()).not.toHaveProperty("x-profile-token");
  });

  it("omits the profile headers entirely when no profile is selected", async () => {
    fetchMock.mockResolvedValue(json({ lists: [] }));

    await api.getLists();

    expect(lastHeaders()).not.toHaveProperty("x-profile-id");
    expect(lastHeaders()).not.toHaveProperty("x-profile-token");
  });

  it("sets a JSON content type only for requests with a body", async () => {
    fetchMock.mockResolvedValue(json({ lists: [] }));
    await api.getLists();
    expect(lastHeaders()).not.toHaveProperty("Content-Type");

    fetchMock.mockClear();
    fetchMock.mockResolvedValue(json({ list: { id: "1" } }));
    await api.createList("Watch later");
    expect(lastHeaders()["Content-Type"]).toBe("application/json");
  });
});

describe("request 401 handling", () => {
  it("forgets the session and announces it when the session itself is rejected", async () => {
    const onUnauthorized = vi.fn();
    window.addEventListener("fetch:unauthorized", onUnauthorized);
    fetchMock.mockResolvedValue(unauthorized());

    await expect(api.getLists()).rejects.toThrow(ApiError);

    expect(runtimeConfig.getSessionId()).toBe("");
    expect(runtimeConfig.hasSession()).toBe(false);
    expect(onUnauthorized).toHaveBeenCalledOnce();
    window.removeEventListener("fetch:unauthorized", onUnauthorized);
  });

  it("says why the app opened, and notes what the session had picked (#1142)", async () => {
    const onUnauthorized = vi.fn();
    window.addEventListener("fetch:unauthorized", onUnauthorized);
    runtimeConfig.noteAccount("account-1");
    runtimeConfig.setProfileId("profile-7");
    fetchMock.mockResolvedValue(unauthorized());

    await expect(api.getLists()).rejects.toThrow(ApiError);

    // The event carries its reason, for App to tell the sign-in card.
    const event = onUnauthorized.mock.calls[0]?.[0] as Event | undefined;
    expect(event).toBeInstanceOf(CustomEvent);
    expect((event as CustomEvent).detail).toEqual({ reason: "expired" });
    // The note names the account and the profile it had picked, once.
    expect(runtimeConfig.takeSessionEnded()).toEqual({ accountId: "account-1", profileId: "profile-7" });
    expect(runtimeConfig.takeSessionEnded()).toBeNull();
    window.removeEventListener("fetch:unauthorized", onUnauthorized);
  });

  it("leaves no note when the tab never learned whose session it was", async () => {
    runtimeConfig.noteAccount(null);
    fetchMock.mockResolvedValue(unauthorized());

    await expect(api.getLists()).rejects.toThrow(ApiError);

    expect(runtimeConfig.takeSessionEnded()).toBeNull();
  });

  it("keeps the session on a route-level 401 that carries no WWW-Authenticate header", async () => {
    const onUnauthorized = vi.fn();
    window.addEventListener("fetch:unauthorized", onUnauthorized);
    fetchMock.mockResolvedValue(routeError(401, { error: "Incorrect PIN." }));

    await expect(api.getLists()).rejects.toThrow("Incorrect PIN.");

    expect(runtimeConfig.getSessionId()).toBe("session-1");
    expect(onUnauthorized).not.toHaveBeenCalled();
    window.removeEventListener("fetch:unauthorized", onUnauthorized);
  });

  it("drops the profile selection when profile verification is required", async () => {
    const onLocked = vi.fn();
    window.addEventListener("fetch:profile-locked", onLocked);
    runtimeConfig.setProfileId("profile-1");
    fetchMock.mockResolvedValue(
      routeError(401, { error: "Profile verification required", code: "profile_verification_required" })
    );

    await expect(api.getLists()).rejects.toThrow(ApiError);

    expect(runtimeConfig.getProfileId()).toBe("");
    expect(onLocked).toHaveBeenCalledOnce();
    // The session is unrelated to a locked profile and must survive.
    expect(runtimeConfig.getSessionId()).toBe("session-1");
    window.removeEventListener("fetch:profile-locked", onLocked);
  });

  it("does not treat the profile_verification_required code on a non-401 as a lock", async () => {
    const onLocked = vi.fn();
    window.addEventListener("fetch:profile-locked", onLocked);
    runtimeConfig.setProfileId("profile-1");
    fetchMock.mockResolvedValue(routeError(403, { error: "Forbidden", code: "profile_verification_required" }));

    await expect(api.getLists()).rejects.toThrow(ApiError);

    expect(runtimeConfig.getProfileId()).toBe("profile-1");
    expect(onLocked).not.toHaveBeenCalled();
    window.removeEventListener("fetch:profile-locked", onLocked);
  });
});

describe("request error reporting", () => {
  it("surfaces the API's error message and status", async () => {
    fetchMock.mockResolvedValue(routeError(404, { error: "List not found" }));

    const err = await api.getLists().catch((e: unknown) => e);

    expect(err).toBeInstanceOf(ApiError);
    expect((err as ApiError).message).toBe("List not found");
    expect((err as ApiError).status).toBe(404);
  });

  it("says what a status means rather than showing a proxy's HTML page", async () => {
    fetchMock.mockResolvedValue(new Response("<html>502 Bad Gateway</html>", { status: 502 }));

    await expect(api.getLists()).rejects.toThrow("The server isn't available right now. Try again in a moment.");
  });

  it("keeps an unhandled exception's own text off the screen", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ statusCode: 500, error: "Internal Server Error", message: "Cannot read properties of undefined (reading 'id')" }), {
        status: 500,
        headers: { "content-type": "application/json" },
      })
    );

    await expect(api.getLists()).rejects.toThrow("Something went wrong on the server. Try again in a moment.");
  });

  it("shows a 5xx sentence the API wrote on purpose", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ error: "Could not reach MDBList. Try again in a moment." }), {
        status: 502,
        headers: { "content-type": "application/json" },
      })
    );

    await expect(api.getLists()).rejects.toThrow("Could not reach MDBList. Try again in a moment.");
  });

  it("says what a status means when the body is empty", async () => {
    fetchMock.mockResolvedValue(new Response("", { status: 500 }));

    await expect(api.getLists()).rejects.toThrow("Something went wrong on the server. Try again in a moment.");
  });

  it("never shows a bare reason phrase as the message", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ statusCode: 429, error: "Too Many Requests", message: "Rate limit exceeded, retry in 1 minute" }), {
        status: 429,
        headers: { "content-type": "application/json" },
      })
    );

    const err = await api.getLists().catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect((err as ApiError).message).toBe("Slow down — too many requests in a short time. Try again in a moment.");
    expect((err as ApiError).status).toBe(429);
  });

  it("says how long to wait on a 429 that carries Retry-After", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ statusCode: 429, error: "Too Many Requests", message: "Rate limit exceeded" }), {
        status: 429,
        headers: { "content-type": "application/json", "retry-after": "12" },
      })
    );

    const err = await api.getLists().catch((e: unknown) => e);
    expect((err as ApiError).message).toBe("Slow down — too many requests in a short time. Try again in 12 seconds.");
    expect((err as ApiError).retryAfterSec).toBe(12);
  });

  it("uses Fastify's message when the error field is only the reason phrase", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ statusCode: 400, error: "Bad Request", message: "body/name must be a string" }), {
        status: 400,
        headers: { "content-type": "application/json" },
      })
    );

    await expect(api.getLists()).rejects.toThrow("body/name must be a string");
  });

  it("explains that the URL points at the wrong server when HTML comes back with a 200", async () => {
    fetchMock.mockResolvedValue(
      new Response("<!doctype html>", { status: 200, headers: { "content-type": "text/html" } })
    );

    await expect(api.getLists()).rejects.toThrow(/points to the Fetch API server/);
  });

  it("reports an unreachable API rather than a bare network error", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));

    await expect(api.getLists()).rejects.toThrow(/Can't reach the server/);
  });

  it("says the device is offline instead of blaming the server when there is no network", async () => {
    const onLine = vi.spyOn(navigator, "onLine", "get").mockReturnValue(false);
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));

    try {
      await expect(api.getLists()).rejects.toThrow(/You're offline/);
      await expect(api.getLists()).rejects.not.toThrow(/API server is running/);
    } finally {
      onLine.mockRestore();
    }
  });

  it("rethrows the caller's AbortError untouched when a request is cancelled on purpose", async () => {
    const controller = new AbortController();
    const abortError = new DOMException("The operation was aborted.", "AbortError");
    fetchMock.mockImplementation(() => {
      controller.abort();
      return Promise.reject(abortError);
    });

    await expect(api.search("movie", "dune", controller.signal)).rejects.toBe(abortError);
  });
});

describe("validated responses", () => {
  // The whole point of parsing these three: an older API's answer takes down
  // the one request that asked for it, not the app. Everything below asserts
  // the failure is a rejected promise the caller can catch — which is what the
  // calendar, the shelf and the history page each already do to show their own
  // error state.
  it("rejects a calendar entry with no airDate instead of handing it to a .split", async () => {
    fetchMock.mockResolvedValue(
      json({ calendar: [{ seriesImdbId: "tt1", seriesName: "Show", poster: null, season: 1, episode: 1, episodeName: "Pilot", overview: null }] })
    );

    await expect(api.getCalendar()).rejects.toThrow(/FETCH_IMAGE_TAG/);
  });

  it("keeps the parser's field path as the cause, and off the screen", async () => {
    fetchMock.mockResolvedValue(json({ calendar: [{ seriesImdbId: 1 }] }));

    const error = await api.getCalendar().catch((err: unknown) => err);
    expect(error).toBeInstanceOf(Error);
    // What the user reads names the likely cause — two containers on different
    // image tags — rather than a field path.
    expect((error as Error).message).not.toMatch(/calendar\[0\]/);
    expect((error as Error).cause).toBeInstanceOf(ApiContractError);
    expect(((error as Error).cause as Error).message).toMatch(/calendar\[0\]\.seriesImdbId/);
  });

  it("rejects a progress row that cannot say which episode is next", async () => {
    fetchMock.mockResolvedValue(
      json({ progress: [{ imdbId: "tt1", name: "Show", lastSeason: 1, lastEpisode: 2 }] })
    );

    await expect(api.getSeriesProgress()).rejects.toThrow(Error);
  });

  it("rejects a history event with no id, which every row's controls act on", async () => {
    fetchMock.mockResolvedValue(
      json({ history: [{ imdbId: "tt1", type: "movie", name: "Film", watchedAt: "2026-01-01T00:00:00.000Z", dateUnknown: false }] })
    );

    await expect(api.getWatchHistory()).rejects.toThrow(Error);
  });

  it("passes a well-formed response straight through", async () => {
    const entry = {
      kind: "episode",
      seriesImdbId: "tt0903747",
      seriesName: "Breaking Bad",
      poster: null,
      still: null,
      backdrop: null,
      season: 5,
      episode: 14,
      episodeName: "Ozymandias",
      airDate: "2026-09-14",
      airsAt: null,
      watched: false,
      overview: null,
      finale: "season",
    };
    fetchMock.mockResolvedValue(json({ calendar: [entry] }));

    await expect(api.getCalendar()).resolves.toEqual({ calendar: [entry] });
  });

  // A network or auth failure is not a contract failure, and must not be
  // reported as one — the message would send a self-hoster to check image tags
  // over an expired token.
  it("leaves a non-contract failure alone", async () => {
    fetchMock.mockResolvedValue(routeError(503, { error: "TMDB unavailable" }));

    await expect(api.getCalendar()).rejects.toThrow(ApiError);
  });
});

describe("request response decoding", () => {
  it("resolves to undefined for a 204", async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));

    await expect(api.deleteList("list-1")).resolves.toBeUndefined();
  });

  it("accepts vendor +json content types", async () => {
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ lists: [] }), {
        status: 200,
        headers: { "content-type": "application/vnd.fetch+json" },
      })
    );

    await expect(api.getLists()).resolves.toEqual({ lists: [] });
  });
});

describe("verifyProfile", () => {
  it("sends the PIN and leaves the capability to the cookie the API sets", async () => {
    fetchMock.mockResolvedValue(json({ id: "profile-1", name: "Ben" }));

    await expect(api.verifyProfile("profile-1", "1234")).resolves.toEqual({ id: "profile-1", name: "Ben" });

    expect(lastRequestInit().body).toBe(JSON.stringify({ pin: "1234" }));
    expect(lastRequestInit().credentials).toBe("include");
    expect(window.localStorage.getItem("fetch_profile_token")).toBeNull();
  });

  it("sends an empty body when the profile has no PIN", async () => {
    fetchMock.mockResolvedValue(json({ id: "profile-1", name: "Ben" }));

    await api.verifyProfile("profile-1");

    expect(lastRequestInit().body).toBe("{}");
  });
});

describe("signing in", () => {
  it("records the session id from the response, never a token", async () => {
    runtimeConfig.clearSession();
    fetchMock.mockResolvedValue(json({ account: { id: "a1", username: "ben", isAdmin: false }, sessionId: "session-2" }));

    await api.login("ben", "hunter22");

    expect(lastHeaders()["X-Fetch-Client"]).toBe("web");
    expect(lastRequestInit().credentials).toBe("include");
    expect(runtimeConfig.getSessionId()).toBe("session-2");
    expect(runtimeConfig.hasSession()).toBe(true);
    expect(window.localStorage.getItem("fetch_token")).toBeNull();
  });

  it("gives the same account its profile back after a session expired (#1142)", async () => {
    runtimeConfig.clearSession();
    // What the 401 that ended the last session left behind: a note of the
    // account and the profile it had picked. `clearSession` is all the 401
    // itself cleared — the profile id survives it.
    runtimeConfig.noteAccount("a1");
    runtimeConfig.setProfileId("profile-7");
    runtimeConfig.rememberSessionEnded();
    runtimeConfig.clearSession();
    fetchMock.mockResolvedValue(json({ account: { id: "a1", username: "ben", isAdmin: false }, sessionId: "session-3" }));

    await api.login("ben", "hunter22");

    expect(runtimeConfig.getSessionId()).toBe("session-3");
    expect(runtimeConfig.getProfileId()).toBe("profile-7");
    // The note is spent; the next sign-in decides on its own again.
    expect(runtimeConfig.takeSessionEnded()).toBeNull();
  });

  it("clears the profile a different account signs back in to", async () => {
    runtimeConfig.clearSession();
    runtimeConfig.noteAccount("a1");
    runtimeConfig.setProfileId("profile-7");
    runtimeConfig.rememberSessionEnded();
    runtimeConfig.clearSession();
    fetchMock.mockResolvedValue(json({ account: { id: "a2", username: "sam", isAdmin: false }, sessionId: "session-3" }));

    await api.login("sam", "hunter22");

    expect(runtimeConfig.getSessionId()).toBe("session-3");
    expect(runtimeConfig.getProfileId()).toBe("");
  });

  it("forgets the session on sign-out even when the API can't be reached", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));

    await expect(api.logout()).rejects.toThrow();

    expect(runtimeConfig.hasSession()).toBe(false);
  });
});

describe("moving a pre-cookie sign-in into the cookie", () => {
  beforeEach(() => {
    runtimeConfig.clearSession();
  });

  it("exchanges a stored session token once and deletes it", async () => {
    window.localStorage.setItem("fetch_token", "fs1_legacy");
    window.localStorage.setItem("fetch_profile_token", "v1.123.sig");
    runtimeConfig.setProfileId("profile-1");
    fetchMock.mockResolvedValue(json({ account: { id: "a1", username: "ben", isAdmin: false }, sessionId: "session-9" }));

    await migrateLegacySession();

    const [url, init] = first(fetchMock.mock.calls, "fetch call") as [string, RequestInit];
    expect(url).toBe(`${runtimeConfig.getApiBase()}/auth/session`);
    expect(init.method).toBe("POST");
    expect(init.credentials).toBe("include");
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe("Bearer fs1_legacy");
    expect(headers["X-Fetch-Client"]).toBe("web");
    // The PIN capability moves with it.
    expect(headers["x-profile-token"]).toBe("v1.123.sig");
    expect(headers["x-profile-id"]).toBe("profile-1");

    expect(window.localStorage.getItem("fetch_token")).toBeNull();
    expect(window.localStorage.getItem("fetch_profile_token")).toBeNull();
    expect(runtimeConfig.getSessionId()).toBe("session-9");
    expect(runtimeConfig.getLegacyBearer()).toBe("");
  });

  it("deletes a token the API turns down, leaving the browser signed out", async () => {
    window.localStorage.setItem("fetch_token", "fs1_revoked");
    fetchMock.mockResolvedValue(unauthorized());

    await migrateLegacySession();

    expect(window.localStorage.getItem("fetch_token")).toBeNull();
    expect(runtimeConfig.hasSession()).toBe(false);
  });

  it("keeps the token for next time, and uses it for now, when the API is unreachable", async () => {
    window.localStorage.setItem("fetch_token", "fs1_legacy");
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));

    await migrateLegacySession();

    expect(window.localStorage.getItem("fetch_token")).toBe("fs1_legacy");
    expect(runtimeConfig.getLegacyBearer()).toBe("fs1_legacy");
    expect(runtimeConfig.hasSession()).toBe(true);
  });

  it("takes a pre-accounts API token out of storage, keeping it only for the first-run form", async () => {
    window.localStorage.setItem("fetch_token", "the-api-token");

    await migrateLegacySession();

    expect(fetchMock).not.toHaveBeenCalled();
    expect(window.localStorage.getItem("fetch_token")).toBeNull();
    expect(runtimeConfig.getLegacyApiToken()).toBe("the-api-token");
    expect(runtimeConfig.hasSession()).toBe(false);
  });

  it("does nothing at all when there is nothing to move", async () => {
    await migrateLegacySession();

    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("back from single sign-on", () => {
  beforeEach(() => {
    runtimeConfig.clearSession();
  });
  afterEach(() => {
    window.history.replaceState(null, "", "/");
  });

  it("records the session the callback set as a cookie, and clears the address", async () => {
    window.history.replaceState(null, "", "/#sso=signed-in");
    fetchMock.mockResolvedValue(json({ account: { id: "a1", username: "ben", isAdmin: false }, sessionId: "session-sso" }));

    await finishSsoSignIn();

    const [url, init] = first(fetchMock.mock.calls, "fetch call") as [string, RequestInit];
    expect(url).toBe(`${runtimeConfig.getApiBase()}/auth/session`);
    expect(init.method).toBe("POST");
    expect(init.credentials).toBe("include");
    expect((init.headers as Record<string, string>).Authorization).toBeUndefined();
    expect(runtimeConfig.getSessionId()).toBe("session-sso");
    expect(window.location.hash).toBe("");
  });

  it("does nothing on an ordinary load", async () => {
    await finishSsoSignIn();

    expect(fetchMock).not.toHaveBeenCalled();
    expect(runtimeConfig.hasSession()).toBe(false);
  });

  it("stays signed out when there turns out to be no session", async () => {
    window.history.replaceState(null, "", "/#sso=signed-in");
    fetchMock.mockResolvedValue(unauthorized());

    await finishSsoSignIn();

    expect(runtimeConfig.hasSession()).toBe(false);
  });
});

describe("runtimeConfig", () => {
  it("removes the session id rather than storing a blank one", () => {
    runtimeConfig.setSessionId("  ");

    expect(window.localStorage.getItem(runtimeConfig.sessionIdKey)).toBeNull();
    expect(runtimeConfig.getSessionId()).toBe("");
  });

  /*
   * The scope used to start empty and only move when something wrote to it —
   * which, on a plain reload, was the shell's own profile fetch calling
   * setProfileId with the id that was already in storage. That is not an
   * identity change, but it stepped the scope from "" to "profile#0" a second
   * into the session, clearing the cache and telling every mounted consumer its
   * value belonged to someone else. Route pages refetch on mount and never
   * noticed; the rail, which holds the profile's lists and never remounts, lost
   * them for the life of the tab.
   */
  it("names the cache scope from stored identity at startup, not on the first write", async () => {
    window.localStorage.setItem("fetch_profile_id", "profile-9");
    vi.resetModules();

    const { getCacheScope } = await import("./utils/dataCache");
    await import("./api");

    expect(getCacheScope()).toContain("profile-9");
  });

  it("clears the profile id", () => {
    runtimeConfig.setProfileId("profile-1");

    runtimeConfig.clearProfileId();

    expect(runtimeConfig.getProfileId()).toBe("");
  });
});

describe("API response cache on sign-out", () => {
  let cachesDelete: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    cachesDelete = vi.fn().mockResolvedValue(true);
    vi.stubGlobal("caches", { delete: cachesDelete });
  });

  it("drops the cache when the session changes", async () => {
    runtimeConfig.setSessionId("session-2");
    await Promise.resolve();

    expect(cachesDelete).toHaveBeenCalledWith("api-runtime-v1");
  });

  it("drops the cache when the session is cleared on sign-out", async () => {
    runtimeConfig.clearSession();
    await Promise.resolve();

    expect(cachesDelete).toHaveBeenCalledWith("api-runtime-v1");
  });

  it("leaves the cache alone when the same session is written back", async () => {
    runtimeConfig.setSessionId("session-1");
    await Promise.resolve();

    expect(cachesDelete).not.toHaveBeenCalled();
  });

  it("drops the cache when the profile is cleared", async () => {
    runtimeConfig.clearProfileId();
    await Promise.resolve();

    expect(cachesDelete).toHaveBeenCalledWith("api-runtime-v1");
  });

  it("purges on a 401 from the bearer-token middleware", async () => {
    fetchMock.mockResolvedValue(unauthorized());

    await expect(api.getLists()).rejects.toThrow();

    expect(runtimeConfig.getSessionId()).toBe("");
    expect(cachesDelete).toHaveBeenCalledWith("api-runtime-v1");
  });

  it("still signs out when Cache Storage rejects", async () => {
    cachesDelete.mockRejectedValue(new Error("unavailable"));

    runtimeConfig.clearSession();
    await Promise.resolve();

    expect(runtimeConfig.getSessionId()).toBe("");
  });
});

/*
 * Which cached pages a write is allowed to take down with it.
 *
 * Every mutation used to call `invalidateAll()`, so rating one episode dropped
 * the lists page's rows and the calendar's alongside the
 * stats it actually moved — and the next visit to any of them was a full
 * refetch behind a skeleton, which is the wait the cache exists to remove.
 */
describe("memory cache invalidation after a mutation", () => {
  it("keeps a write inside the domain it can reach", () => {
    // More than one prefix: the Shelf's grid is the union of every list, and
    // Discover's watchlist rail a copy of one, each cached under its own key,
    // so adding a title has to move all of them.
    expect(invalidatedCachePrefixes("/lists/watchlist/items")).toEqual(["lists:", "shelf:", cacheKeys.watchlist]);
    expect(invalidatedCachePrefixes("/ratings")).toEqual(["stats:", "dash:"]);
  });

  it("treats every way of recording a watch as one domain", () => {
    // The Shelf's resume points too: a logged watch clears the title's on the server.
    const watchDomain = ["dash:", "history:", "stats:", "calendar:", "shelf:playback"];
    for (const path of [
      "/watch",
      "/watch/evt-1",
      "/checkin?log=true",
      "/series/tt1/watch-next",
      "/series/tt1/season/2/episode/3/watch",
      "/series/tt1/season/2/watch-all",
      "/show/tt1/drop",
    ]) {
      expect(invalidatedCachePrefixes(path)).toEqual(watchDomain);
    }
  });

  it("drops everything for anything it doesn't recognise", () => {
    // A Trakt import writes thousands of watch rows and a metadata refresh
    // changes every poster, so these really do mean everything — and so does a
    // route added later that nobody remembered to list here.
    expect(invalidatedCachePrefixes("/trakt/import")).toBeNull();
    expect(invalidatedCachePrefixes("/metadata/refresh-all")).toBeNull();
    expect(invalidatedCachePrefixes("/settings/preferences")).toBeNull();
    expect(invalidatedCachePrefixes("/some/future/endpoint")).toBeNull();
  });

  it("never mistakes /watchlist for the watch domain", () => {
    expect(invalidatedCachePrefixes("/watchlist")).toBeNull();
  });

  it("treats the read-only POSTs as reaching nothing cached", () => {
    expect(invalidatedCachePrefixes("/collections/preview")).toEqual([]);
    expect(invalidatedCachePrefixes("/ai/test")).toEqual([]);
    expect(invalidatedCachePrefixes("/auth/login")).toEqual([]);
    expect(invalidatedCachePrefixes("/auth/logout")).toBeNull();
  });

  it("leaves the lists alone when an episode is marked watched", async () => {
    resetDataCacheForTests();
    writeCache(looseCacheKey(cacheKeys.listsAll), [{ id: "watchlist" }]);
    writeCache(looseCacheKey(cacheKeys.progress), [{ imdbId: "tt1" }]);
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));

    await api.markEpisodeWatched("tt1", 2, 3);

    expect(readCache(cacheKeys.progress)).toBeUndefined();
    expect(readCache(cacheKeys.listsAll)).toEqual([{ id: "watchlist" }]);
  });

  it("drops every page when the mutation is one with no mapping", async () => {
    resetDataCacheForTests();
    writeCache(looseCacheKey(cacheKeys.listsAll), [{ id: "watchlist" }]);
    writeCache(looseCacheKey(cacheKeys.progress), [{ imdbId: "tt1" }]);
    fetchMock.mockResolvedValue(json({ imported: {} }));

    await api.traktImport();

    expect(readCache(cacheKeys.listsAll)).toBeUndefined();
    expect(readCache(cacheKeys.progress)).toBeUndefined();
  });

  it("invalidates even when the write failed", async () => {
    // A half-failed write can still have landed server-side.
    resetDataCacheForTests();
    writeCache(looseCacheKey(cacheKeys.progress), [{ imdbId: "tt1" }]);
    fetchMock.mockResolvedValue(routeError(500, { error: "nope" }));

    await expect(api.markEpisodeWatched("tt1", 2, 3)).rejects.toThrow();

    expect(readCache(cacheKeys.progress)).toBeUndefined();
  });
});

describe("writes the service worker is holding", () => {
  /** The 202 sw.js synthesises for a write it queued rather than sent. */
  const queued = () =>
    new Response(JSON.stringify({ queued: true }), {
      status: 202,
      headers: { "content-type": "application/json", "x-fetch-queued": "1" },
    });

  it("tells the caller the write is saved, not that it failed", async () => {
    // The old answer here was "You're offline – this needs a connection", which
    // is now the wrong half of the truth: the worker has the write and will
    // send it. A caller that knows a watch stays true can keep its optimistic
    // state on this, which it could never do on a network error.
    fetchMock.mockResolvedValue(queued());

    await expect(api.markEpisodeWatched("tt1", 2, 3)).rejects.toThrow(OfflineWriteQueuedError);
  });

  it("does not mistake a 202 off the wire for one of its own", async () => {
    // Nothing the API sends carries the header, which is synthesised in sw.js.
    fetchMock.mockResolvedValue(
      new Response(JSON.stringify({ accepted: true }), {
        status: 202,
        headers: { "content-type": "application/json" },
      })
    );

    await expect(api.markEpisodeWatched("tt1", 2, 3)).resolves.toEqual({ accepted: true });
  });

  it("still drops the pages that write will change", async () => {
    // The write has not landed, but it will, and nothing here will be told when
    // it does — the same over-invalidate-rather-than-serve-stale rule as a write
    // that failed outright.
    resetDataCacheForTests();
    writeCache(looseCacheKey(cacheKeys.progress), [{ imdbId: "tt1" }]);
    fetchMock.mockResolvedValue(queued());

    await expect(api.markEpisodeWatched("tt1", 2, 3)).rejects.toThrow(OfflineWriteQueuedError);

    expect(readCache(cacheKeys.progress)).toBeUndefined();
  });
});

describe("sharing a GET that is already in flight", () => {
  /**
   * A fetch that stays pending until the test lets it answer, with a fresh
   * response per call — a `Response` body can only be read once, so two real
   * requests cannot be handed the same one.
   */
  const deferredFetch = () => {
    const pending: ((body: unknown) => void)[] = [];
    fetchMock.mockImplementation(
      () => new Promise<Response>((resolve) => pending.push((body) => resolve(json(body))))
    );
    return (body: unknown) => {
      for (const settle of pending.splice(0)) settle(body);
    };
  };

  it("issues one request for two callers asking for the same thing at once", async () => {
    // What Discover does: several sections load in parallel, and more than
    // one of them wants the same endpoint.
    const answer = deferredFetch();

    const first = api.getWatchStats();
    const second = api.getWatchStats();
    answer({ totalMovies: 3 });

    expect(await first).toEqual({ totalMovies: 3 });
    expect(await second).toEqual({ totalMovies: 3 });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("shares the failure too, rather than leaving one caller waiting", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));

    const first = api.getWatchStats();
    const second = api.getWatchStats();

    await expect(first).rejects.toThrow(/Can't reach the server/);
    await expect(second).rejects.toThrow(/Can't reach the server/);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("does not confuse two different requests", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(json({ metas: [] })));

    await Promise.all([api.getTrending("movie"), api.getTrending("series")]);

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("goes back to the network once the shared request has answered", async () => {
    // The entry lives as long as the request, not as long as the answer —
    // caching the answer is somebody else's job.
    fetchMock.mockImplementation(() => Promise.resolve(json({ totalMovies: 1 })));

    await api.getWatchStats();
    await api.getWatchStats();

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("doesn't let a read asked for after a write join one sent before it", async () => {
    // The page reloads after a save; a read already out from before the save may have read the
    // server before the write landed, so the reload goes out on its own.
    const reads: (() => void)[] = [];
    fetchMock.mockImplementation((_url: unknown, init?: RequestInit) =>
      (init?.method ?? "GET").toUpperCase() === "GET"
        ? new Promise<Response>((resolve) => reads.push(() => resolve(json({ totalMovies: 1 }))))
        : Promise.resolve(json({ ok: true }))
    );

    const before = api.getWatchStats();
    await api.markNextEpisodeWatched("tt1");
    const after = api.getWatchStats();
    for (const settle of reads.splice(0)) settle();
    await Promise.all([before, after]);

    expect(reads).toHaveLength(0);
    expect(fetchMock.mock.calls.filter(([, init]) => ((init as RequestInit | undefined)?.method ?? "GET").toUpperCase() === "GET")).toHaveLength(2);
  });

  it("never shares a write", async () => {
    fetchMock.mockImplementation(() => Promise.resolve(json({ ok: true })));

    await Promise.all([api.markNextEpisodeWatched("tt1"), api.markNextEpisodeWatched("tt1")]);

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("leaves a cancellable request alone", async () => {
    // A caller holding a signal expects to be able to cancel its own request;
    // sharing it would mean cancelling somebody else's answer.
    fetchMock.mockImplementation(() => Promise.resolve(json({ totalMovies: 1 })));
    const controller = new AbortController();

    await Promise.all([api.getWatchStats(controller.signal), api.getWatchStats(controller.signal)]);

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("does not hand a profile the answer fetched for another one", async () => {
    const answer = deferredFetch();

    const before = api.getWatchStats();
    runtimeConfig.setProfileId("22222222-2222-4222-8222-222222222222");
    const after = api.getWatchStats();
    answer({ totalMovies: 7 });

    await before;
    await after;
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  // #539: a kids profile refused something is told what to do, not the rule.
  it("words a parental-authority refusal for the person reading it", async () => {
    fetchMock.mockResolvedValue(
      routeError(403, {
        error: "Switch to a grown-up's profile to loosen parental controls or add a profile",
        code: "parental_authority_required",
      })
    );

    const error = await api.getLists().catch((err: unknown) => err);

    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).code).toBe("parental_authority_required");
    expect((error as ApiError).message).toBe("Only a grown-up's profile can do that. Switch to one to carry on.");
  });

  it("carries a PIN lockout's wait on the error", async () => {
    fetchMock.mockResolvedValue(routeError(429, { error: "Too many incorrect attempts. Try again later.", retryAfterSec: 297.4 }));

    const error = await api.getLists().catch((err: unknown) => err);

    expect((error as ApiError).retryAfterSec).toBe(298);
  });
});

describe("rateLimitedMessage", () => {
  it("names a wait of over a minute in whole minutes, rounded up, never too short", async () => {
    const { rateLimitedMessage } = await import("./api/client");
    // A PIN lockout's retryAfterSec.
    expect(rateLimitedMessage(297.4)).toBe("Slow down — too many requests in a short time. Try again in 5 minutes.");
    expect(rateLimitedMessage(61)).toMatch(/Try again in 2 minutes\.$/);
    expect(rateLimitedMessage(60)).toMatch(/Try again in about a minute\.$/);
    expect(rateLimitedMessage(12)).toMatch(/Try again in 12 seconds\.$/);
    expect(rateLimitedMessage(undefined)).toMatch(/Try again in a moment\.$/);
  });
});

/*
 * index.html starts the Shelf's opening requests during HTML parse. The paths
 * there have to stay what api.ts asks for, or the head start is a wasted
 * request: this runs the real inline script and checks the app claims each.
 */
describe("the index.html preload", () => {
  const preloadScript = () => {
    const html = readFileSync(resolve(__dirname, "../index.html"), "utf8");
    const script = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)]
      .map((m) => m[1] ?? "")
      .find((body) => body.includes("__FETCH_PRELOAD__"));
    if (!script) throw new Error("no preload script in index.html");
    return script;
  };

  const SHELL = ["/profiles", "/auth/me"];

  afterEach(() => {
    delete window.__FETCH_PRELOAD__;
    window.history.replaceState(null, "", "/");
  });

  it("is what the Shelf claims, even with the Shelf's abort signal", async () => {
    window.localStorage.setItem("fetch_session_id", "session-1");
    window.localStorage.setItem("fetch_profile_id", "p1");
    // In the order asked: what Up next leads with, then the shell's two, then the rest (#1735).
    const bodies: [string, unknown][] = [
      ["/playback", { playback: [] }],
      ["/series/progress", { progress: [] }],
      ["/checkin", { checkin: null }],
      ...SHELL.map((path): [string, unknown] => [path, {}]),
      ["/lists/items", { items: [] }],
      ["/lists?fields=summary", { lists: [] }],
      ["/watch/titles", { movies: [], series: [] }],
      ["/watch/history?limit=1&offset=0", { history: [], hasMore: false }],
    ];
    fetchMock.mockImplementation(async (url: string) =>
      json(bodies.find(([path]) => url.endsWith(path))?.[1] ?? {}),
    );

    new Function(preloadScript())();
    expect(fetchMock).toHaveBeenCalledTimes(bodies.length);

    // What ShelfPage's `load` asks for.
    const signal = new AbortController().signal;
    await Promise.all([
      api.getLists(signal),
      api.getAllListItems(signal),
      api.getSeriesProgress(signal),
      api.getCheckin(signal),
      api.getWatchHistory(1, 0, { signal }),
      api.getPlayback(signal),
      api.getWatchedTitles(signal),
      api.getProfiles(),
      api.getMe(),
    ]);

    // All answered by the preload: no second request for any.
    expect(fetchMock.mock.calls.map((call) => call[0])).toEqual(
      bodies.map(([path]) => `${runtimeConfig.getApiBase()}${path}`),
    );
  });

  const openAt = (address: string) => {
    window.localStorage.setItem("fetch_session_id", "session-1");
    window.localStorage.setItem("fetch_profile_id", "p1");
    window.history.replaceState(null, "", address);
    fetchMock.mockImplementation(async () => json({ profiles: [], lists: [], metas: [], devices: [], sessions: [] }));
    new Function(preloadScript())();
    return fetchMock.mock.calls.map((call) => String(call[0]).slice(runtimeConfig.getApiBase().length));
  };

  // Each page's own calls, so a changed query there fails here.
  it.each<[string, () => Promise<unknown>[]]>([
    ["/lists", () => [api.getLists(undefined, { covers: true }), listMembersApi.getSharedLists(undefined, { covers: true })]],
    ["/tv", () => [api.getDevices()]],
    [
      "/discover",
      () => [
        api.getTrending("movie", "week"),
        api.getTrending("series", "week"),
        api.getLists(),
        api.getSeriesProgress(),
        api.getWatchHistory(20, 0, {}),
        api.getWatchedTitles(),
        api.getCheckin(),
        api.getNowPlaying(),
      ],
    ],
  ])("is what %s claims", async (address, calls) => {
    const asked = openAt(address);
    await Promise.all([api.getProfiles(), api.getMe(), ...calls()]);
    // All answered by the head start: nothing asked twice, and nothing left over.
    expect(fetchMock).toHaveBeenCalledTimes(asked.length);
    expect(window.__FETCH_PRELOAD__).toEqual({});
  });

  it("asks for what Discover's lead needs next, as the page would", async () => {
    window.localStorage.setItem("fetch_session_id", "session-1");
    window.localStorage.setItem("fetch_profile_id", "p1");
    window.history.replaceState(null, "", "/discover");
    fetchMock.mockImplementation(async (url: string) =>
      json(
        url.includes("/watch/history")
          ? { history: [{ id: "h1", type: "episode", imdbId: "tt2", seriesImdbId: "tt1", watchedAt: "2026-01-01T00:00:00Z" }] }
          : { lists: [{ id: "c1", kind: "custom" }, { id: "w1", kind: "watchlist" }], metas: [], items: [] }
      )
    );
    new Function(preloadScript())();
    const asked = () => fetchMock.mock.calls.length;
    await vi.waitFor(() => expect(asked()).toBe(SHELL.length + 8 + 2));

    // The first answers are still whole for the page to read.
    expect(await api.getWatchHistory(20, 0, {})).toHaveLength(1);
    expect((await api.getLists()).lists).toHaveLength(2);
    await api.getRecommendationsFor("series", "tt1");
    await api.getListItems("w1");
    expect(asked()).toBe(SHELL.length + 8 + 2);
  });

  it("asks for the trending window this profile chose", () => {
    window.localStorage.setItem(storageKeys.discoverTrendingWindow("p1#0"), "day");
    expect(openAt("/discover")).toContain("/trending?type=movie&window=day");
  });

  it("asks only for the shell's on a TV section, and for nothing on a page it doesn't know", () => {
    expect(openAt("/tv?section=streams")).toEqual(SHELL);
    fetchMock.mockClear();
    expect(openAt("/link")).toEqual([]);
  });

  it("isn't used by a profile switched to while the page's code loads", async () => {
    const asked = openAt("/lists").length;
    runtimeConfig.setProfileId("p2");
    await api.getLists(undefined, { covers: true });
    await listMembersApi.getSharedLists(undefined, { covers: true });
    expect(fetchMock).toHaveBeenCalledTimes(asked + 2);
  });

  it("isn't used long after the page opened", async () => {
    const asked = openAt("/lists").length;
    vi.spyOn(performance, "now").mockReturnValue(31_000);
    await api.getLists(undefined, { covers: true });
    expect(fetchMock).toHaveBeenCalledTimes(asked + 1);
  });
});

describe("getEveryRating", () => {
  const ratings = (from: number, count: number) =>
    Array.from({ length: count }, (_, i) => ({
      imdbId: `tt${from + i}`,
      type: "movie",
      rating: 7,
      note: null,
      ratedAt: "2026-01-01T00:00:00.000Z",
    }));

  it("pages through every rating of a kind until a short page (#1103)", async () => {
    fetchMock
      .mockResolvedValueOnce(json({ ratings: ratings(0, 200) }))
      .mockResolvedValueOnce(json({ ratings: ratings(200, 50) }));

    const res = await api.getEveryRating("movie");

    expect(res.ratings).toHaveLength(250);
    const urls = fetchMock.mock.calls.map((call) => String(call[0]));
    expect(urls).toEqual([
      `${runtimeConfig.getApiBase()}/ratings?type=movie&limit=200`,
      `${runtimeConfig.getApiBase()}/ratings?type=movie&limit=200&offset=200`,
    ]);
  });

  it("stops after a bounded number of pages if every page comes back full", async () => {
    fetchMock.mockImplementation(async () => json({ ratings: ratings(0, 200) }));

    await api.getEveryRating("series");

    expect(fetchMock).toHaveBeenCalledTimes(50);
  });
});
