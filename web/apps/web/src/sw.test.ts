/**
 * The service worker had no test file, and two defects that a test would have
 * caught immediately: its cacheable-path matcher was anchored at the root, so
 * it matched nothing in the reverse-proxy deployment the README documents
 * (`/api/watchlist`, not `/watchlist`), and there was no navigation fallback at
 * all, so every route but "/" failed offline.
 *
 * The worker is exercised through the routes it registers: workbox is mocked
 * down to recording what was handed to `registerRoute`, and the match callbacks
 * are then called with the requests a browser would make.
 */
import { beforeEach, describe, expect, it, vi } from "vitest";

type MatchCallback = (args: { url: URL; request: Partial<Request> }) => unknown;
type RouteHandler = (args: { request: Request }) => Promise<Response>;
type RegisteredRoute = { match: MatchCallback; handler: unknown; method?: string | undefined };

/** A workbox plugin, of which only the one hook these tests exercise matters. */
type CacheKeyPlugin = {
  cacheKeyWillBeUsed: (args: { request: { url: string }; mode: "read" | "write" }) => Promise<string>;
};

const registeredRoutes: RegisteredRoute[] = [];
const messageListeners: ((event: { data?: unknown; waitUntil: (p: Promise<unknown>) => void }) => void)[] = [];
type NotificationClickEvent = {
  notification: { data?: { url?: string }; close: () => void };
  waitUntil: (p: Promise<unknown>) => void;
};
const notificationClickListeners: ((event: NotificationClickEvent) => void)[] = [];

class StrategyStub {
  constructor(public readonly options: { cacheName?: string; plugins?: unknown[]; networkTimeoutSeconds?: number } = {}) {}
}
class NetworkFirstStub extends StrategyStub {}
class StaleWhileRevalidateStub extends StrategyStub {}

/** Stands in for the IndexedDB-backed queue workbox-background-sync provides. */
class QueueStub {
  static instances: QueueStub[] = [];
  entries: { request: Request }[] = [];
  constructor(
    public readonly name: string,
    public readonly options: { onSync?: unknown; maxRetentionTime?: number } = {}
  ) {
    QueueStub.instances.push(this);
  }
  async pushRequest(entry: { request: Request }) { this.entries.push(entry); }
  async unshiftRequest(entry: { request: Request }) { this.entries.unshift(entry); }
  async shiftRequest() { return this.entries.shift(); }
}

vi.mock("workbox-routing", () => ({
  registerRoute: (match: MatchCallback, handler: unknown, method?: string) =>
    registeredRoutes.push({ match, handler, method }),
}));

vi.mock("workbox-precaching", () => ({
  precacheAndRoute: vi.fn(),
  cleanupOutdatedCaches: vi.fn(),
  createHandlerBoundToURL: (url: string) => ({ precachedShell: url }),
}));

vi.mock("workbox-core", () => ({ clientsClaim: vi.fn() }));

vi.mock("workbox-strategies", () => ({
  CacheFirst: StrategyStub,
  NetworkFirst: NetworkFirstStub,
  StaleWhileRevalidate: StaleWhileRevalidateStub,
}));

vi.mock("workbox-cacheable-response", () => ({ CacheableResponsePlugin: StrategyStub }));
vi.mock("workbox-expiration", () => ({ ExpirationPlugin: StrategyStub }));
vi.mock("workbox-background-sync", () => ({ Queue: QueueStub }));

const CONFIG_JS = (apiBase: string) =>
  `window.__FETCH_API_BASE__ = ${JSON.stringify(apiBase)};\nwindow.__FETCH_ADDON_BASE__ = "";\n`;

/**
 * Cache Storage: where the worker keeps the API base across restarts, and where
 * the poster cache lives. Keyed by cache name, because the two are separate
 * caches and the poster key plugin looks in its own.
 */
const caches_ = new Map<string, Map<string, string>>();
const deletedCaches: string[] = [];

const cacheNamed = (name: string) => {
  const existing = caches_.get(name);
  if (existing) return existing;
  const created = new Map<string, string>();
  caches_.set(name, created);
  return created;
};

const stubCacheStorage = () => {
  caches_.clear();
  deletedCaches.length = 0;
  vi.stubGlobal("caches", {
    open: async (name: string) => {
      const entries = cacheNamed(name);
      return {
        match: async (key: string) => (entries.has(key) ? new Response(entries.get(key)) : undefined),
        put: async (key: string, response: Response) => void entries.set(key, await response.text()),
      };
    },
    delete: vi.fn(async (name: string) => {
      deletedCaches.push(name);
      return caches_.delete(name);
    }),
  });
};

/** Loads the worker with `/config.js` answering with the given API base. */
const loadWorker = async (configApiBase: string | null) => {
  registeredRoutes.length = 0;
  messageListeners.length = 0;
  notificationClickListeners.length = 0;
  QueueStub.instances.length = 0;
  notifiedClients.length = 0;
  stubCacheStorage();
  vi.stubGlobal("clients", {
    matchAll: async () => [{ postMessage: (message: unknown) => notifiedClients.push(message) }],
  });
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: string) =>
      String(input).endsWith("/config.js") && configApiBase !== null
        ? new Response(CONFIG_JS(configApiBase))
        : new Response("", { status: 404 })
    )
  );
  vi.stubGlobal("addEventListener", (type: string, listener: (event: never) => void) => {
    if (type === "message") messageListeners.push(listener as never);
    if (type === "notificationclick") notificationClickListeners.push(listener as never);
  });

  vi.resetModules();
  // Untyped on purpose: sw.js is worker source, outside the app's module graph.
  // @ts-expect-error -- no declaration file for a plain-JS service worker
  await import("./sw.js");
  // The base is read asynchronously at startup (the install event is what waits
  // on it in a real worker). Until it lands, the tail fallback matches this URL;
  // once it has, nothing off the API's own host does.
  if (configApiBase !== null) {
    await vi.waitFor(() => expect(apiRoute()(apiRequest("https://not-the-api.example/watchlist"))).toBeFalsy());
  }
};

/** Messages the worker posted to open tabs. */
const notifiedClients: unknown[] = [];

/** Delivers a message to the worker and waits for whatever it kept hold of. */
const sendToWorker = async (data: unknown) => {
  const waits: Promise<unknown>[] = [];
  for (const listener of messageListeners) {
    listener({ data, waitUntil: (p) => waits.push(p) });
  }
  await Promise.all(waits);
};

const apiRoutes = () =>
  registeredRoutes.filter((r) => r.handler instanceof StrategyStub && r.handler.options.cacheName === "api-runtime-v1");

/** Whether any of the API cache routes takes a request: the tiers split it, together they cover the table. */
const apiRoute = (): MatchCallback => {
  const routes = apiRoutes();
  if (routes.length === 0) throw new Error("no API cache route registered");
  return (args) => routes.some((route) => route.match(args));
};

/** The strategy the API cache answers a request with. */
const apiStrategyFor = (args: Parameters<MatchCallback>[0]) =>
  apiRoutes().find((route) => route.match(args))?.handler as StrategyStub | undefined;

/** A fetch/XHR the app makes for JSON — not a page navigation, not an image. */
const apiRequest = (href: string) => ({
  url: new URL(href),
  request: { method: "GET", mode: "cors" as RequestMode, destination: "" as RequestDestination },
});

beforeEach(() => {
  vi.unstubAllGlobals();
});

describe("API response caching", () => {
  it("caches the endpoints served under the reverse proxy's /api/ prefix", async () => {
    // README's documented HTTPS deployment: Nginx Proxy Manager forwards /api/
    // to the API container. The root-anchored matcher this replaces matched
    // none of these, leaving the whole cache — and every offline read — dead.
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/watchlist"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/watch/history"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/lists/abc/items"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/watch/stats/detailed"))).toBeTruthy();
  });

  it("caches the same endpoints when the API is mounted at the root of its own host", async () => {
    await loadWorker("http://192.168.1.25:7000");
    const matches = apiRoute();

    expect(matches(apiRequest("http://192.168.1.25:7000/watchlist"))).toBeTruthy();
    expect(matches(apiRequest("http://192.168.1.25:7000/series/progress"))).toBeTruthy();
    expect(matches(apiRequest("http://192.168.1.25:7000/playback"))).toBeTruthy();
  });

  it("caches nothing from another host, whatever the path looks like", async () => {
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://somewhere.else/api/watchlist"))).toBeFalsy();
    // A path that merely starts with the same characters is not under the base.
    expect(matches(apiRequest("https://fetch.example/apifoo/watchlist"))).toBeFalsy();
  });

  it("caches every read-only route the API declares cacheable, not a subset of them", async () => {
    // The worker's list used to be maintained by hand alongside the API's, and
    // had never been told about these three — so `collection`, tags and the
    // anime catalog were all read-only routes the API
    // tiers for caching that nonetheless did nothing offline. Both sides now
    // read one table (@fetch/shared/api-cache-routes).
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/collection"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/tags"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/anime"))).toBeTruthy();
  });

  it("caches the per-profile routes the API keeps out of the browser's own cache", async () => {
    // These are deliberately *not* in the API's long-lived `metadata` tier: the
    // bundle carries the profile's dropped flag and the two recommendation
    // feeds come from its watch history, and nothing in the app can reach into
    // the browser's HTTP cache to invalidate them. This cache is different —
    // INVALIDATE_API_CACHE drops it whole on any mutation and on a profile
    // switch — so caching them here is safe, and is what makes them readable
    // offline.
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/meta/movie/tt1/bundle"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/recommendations/personal"))).toBeTruthy();
    expect(matches(apiRequest("https://fetch.example/api/recommendations/ai"))).toBeTruthy();
  });

  it("does not cache a maintenance route that merely reads like a cacheable one", async () => {
    // `/metadata/*` rebuilds the metadata cache; `/meta/*` reads it.
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/metadata/sync"))).toBeFalsy();
    expect(matches(apiRequest("https://fetch.example/api/metadata/anime-search?q=bebop"))).toBeFalsy();
  });

  it("leaves write endpoints and anything unlisted to the network", async () => {
    await loadWorker("https://fetch.example/api");
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/search?q=dune"))).toBeFalsy();
    expect(matches(apiRequest("https://fetch.example/api/settings/job-status"))).toBeFalsy();
  });

  it("falls back to matching the path tail before the API base is known", async () => {
    // No config.js (the dev server, or a first load that raced the install).
    await loadWorker(null);
    const matches = apiRoute();

    expect(matches(apiRequest("https://fetch.example/api/watchlist"))).toBeTruthy();
    expect(matches(apiRequest("http://192.168.1.25:7000/watchlist"))).toBeTruthy();
  });

  it("never caches a write, only the reads it is safe to serve stale", async () => {
    await loadWorker("https://fetch.example/api");

    expect(
      apiRoute()({
        url: new URL("https://fetch.example/api/lists/abc/items"),
        request: { method: "POST", mode: "cors" as RequestMode, destination: "" as RequestDestination },
      })
    ).toBeFalsy();
  });

  it("never caches a page navigation, even to a path the API also serves", async () => {
    // "/lists" is both an API endpoint and a React Router route.
    await loadWorker("https://fetch.example/api");

    expect(
      apiRoute()({
        url: new URL("https://fetch.example/lists"),
        request: { method: "GET", mode: "navigate" as RequestMode, destination: "document" as RequestDestination },
      })
    ).toBeFalsy();
  });

  it("takes the API base from the page, which is the only place a per-device override exists", async () => {
    await loadWorker("https://fetch.example/api");
    expect(apiRoute()(apiRequest("https://override.example/watchlist"))).toBeFalsy();

    await sendToWorker({ type: "SET_API_BASE", apiBase: "https://override.example" });

    expect(apiRoute()(apiRequest("https://override.example/watchlist"))).toBeTruthy();
    expect(apiRoute()(apiRequest("https://fetch.example/api/watchlist"))).toBeFalsy();
  });

  it("keeps matching the path tail when the page reports an empty API base", async () => {
    // A page whose config.js was never written sends "". Nothing is known
    // either way here, so the fallback has to survive the message.
    await loadWorker(null);

    await sendToWorker({ type: "SET_API_BASE", apiBase: "" });

    expect(apiRoute()(apiRequest("https://fetch.example/api/watchlist"))).toBeTruthy();
    expect(apiRoute()(apiRequest("http://192.168.1.25:7000/watchlist"))).toBeTruthy();
  });

  it("does not let an empty API base clobber one it already knew", async () => {
    await loadWorker("https://fetch.example/api");

    await sendToWorker({ type: "SET_API_BASE", apiBase: "" });

    expect(apiRoute()(apiRequest("https://fetch.example/api/watchlist"))).toBeTruthy();
    // Falling back to the tail match here would start caching another host's
    // responses under this origin's cache.
    expect(apiRoute()(apiRequest("https://somewhere.else/watchlist"))).toBeFalsy();
  });
});

describe("offline navigation", () => {
  const navigation = (href: string) => ({
    url: new URL(href),
    request: { method: "GET", mode: "navigate" as RequestMode, destination: "document" as RequestDestination },
  });

  const navigationRoute = () =>
    registeredRoutes.find(
      (r) => typeof r.handler === "object" && r.handler !== null && "precachedShell" in r.handler
    );

  it("answers any in-app route from the precached shell", async () => {
    // Without this, only "/" worked offline (precacheAndRoute's directoryIndex);
    // /lists, /search and a refresh on /history all hit the network and failed.
    await loadWorker("https://fetch.example/api");
    const route = navigationRoute();

    expect(route?.handler).toEqual({ precachedShell: "/index.html" });
    expect(route?.match(navigation("https://fetch.example/lists"))).toBeTruthy();
    expect(route?.match(navigation("https://fetch.example/calendar"))).toBeTruthy();
  });

  it("leaves navigations to the API itself alone", async () => {
    // A same-origin API is only a path away, and someone opening /api/health in
    // a tab wants the API's answer, not the app shell.
    await loadWorker("https://fetch.example/api");

    expect(navigationRoute()?.match(navigation("https://fetch.example/api/health"))).toBeFalsy();
  });

  it("leaves this origin's /api and /addon to the web container's proxy, whatever base it knows", async () => {
    // The web container answers both paths itself (#790), so the add-on's
    // manifest link opened in a tab has to reach the add-on, not the shell —
    // including before the worker has learned any base.
    await loadWorker(null);
    const here = (path: string) => navigation(new URL(path, self.location.origin).href);

    expect(navigationRoute()?.match(here("/addon/u/p1/key/manifest.json"))).toBeFalsy();
    expect(navigationRoute()?.match(here("/addon"))).toBeFalsy();
    expect(navigationRoute()?.match(here("/api/health"))).toBeFalsy();
    // A route that merely starts with the same letters is still the app's.
    expect(navigationRoute()?.match(here("/addons-help"))).toBeTruthy();
    expect(navigationRoute()?.match(here("/settings"))).toBeTruthy();
  });

  it("does not intercept the app's own fetches", async () => {
    await loadWorker("https://fetch.example/api");

    expect(navigationRoute()?.match(apiRequest("https://fetch.example/api/watchlist"))).toBeFalsy();
  });
});

describe("runtime config", () => {
  it("keeps the last config.js for an offline cold start (#1057)", async () => {
    // NetworkOnly left an offline page with no __FETCH_API_BASE__, so a
    // deployment with its API elsewhere fell back to <origin>/api and every
    // request missed the cache. The live copy still wins whenever it answers.
    await loadWorker("https://api.example");
    const route = registeredRoutes.find((r) => r.match({ url: new URL("/config.js", self.location.origin), request: {} }));
    const handler = route?.handler as StrategyStub;

    expect(handler).toBeInstanceOf(StrategyStub);
    expect(handler.options.cacheName).toBe("runtime-config-v1");
    expect(route?.match({ url: new URL("https://elsewhere.example/config.js"), request: {} })).toBeFalsy();
  });
});

describe("API cache strategies", () => {
  it("asks the network first for what a profile watches, and keeps title facts stale-while-revalidate", async () => {
    // Up next and resume points change on the TV, which never drops this cache:
    // answered stale-first, an open Shelf was always one read behind it.
    await loadWorker("https://fetch.example/api");
    for (const path of ["playback", "series/progress", "watch/titles", "watch/history", "continue", "calendar"]) {
      const strategy = apiStrategyFor(apiRequest(`https://fetch.example/api/${path}`));
      expect(strategy, path).toBeInstanceOf(NetworkFirstStub);
      expect(strategy?.options.networkTimeoutSeconds, path).toBeGreaterThan(0);
    }
    expect(apiStrategyFor(apiRequest("https://fetch.example/api/meta/movie/tt1"))).toBeInstanceOf(StaleWhileRevalidateStub);
    expect(apiStrategyFor(apiRequest("https://fetch.example/api/meta/movie/tt1/bundle"))).toBeInstanceOf(NetworkFirstStub);
  });

  it("splits the tiers the same way before the API base is known", async () => {
    await loadWorker(null);
    expect(apiStrategyFor(apiRequest("https://fetch.example/api/playback"))).toBeInstanceOf(NetworkFirstStub);
    expect(apiStrategyFor(apiRequest("https://fetch.example/api/trending/movie"))).toBeInstanceOf(StaleWhileRevalidateStub);
  });
});

describe("API cache keys", () => {
  type ApiKeyPlugin = { cacheKeyWillBeUsed: (args: { request: Request }) => Promise<string> };

  const apiKeyPlugin = (): ApiKeyPlugin => {
    const route = registeredRoutes.find(
      (r) => r.handler instanceof StrategyStub && r.handler.options.cacheName === "api-runtime-v1"
    );
    const plugins = (route?.handler as StrategyStub | undefined)?.options.plugins ?? [];
    const plugin = plugins.find(
      (p): p is ApiKeyPlugin => typeof (p as ApiKeyPlugin).cacheKeyWillBeUsed === "function"
    );
    if (!plugin) throw new Error("no cache-key plugin on the API route");
    return plugin;
  };

  const keyFor = (headers: Record<string, string>) =>
    apiKeyPlugin().cacheKeyWillBeUsed({
      request: new Request("https://fetch.example/api/watchlist", { headers }),
    });

  it("partitions by session id now that the session is a cookie nobody can read", async () => {
    await loadWorker("https://fetch.example/api");

    const a = await keyFor({ "X-Fetch-Session": "session-a", "x-profile-id": "p1" });
    const b = await keyFor({ "X-Fetch-Session": "session-b", "x-profile-id": "p1" });
    const aAgain = await keyFor({ "X-Fetch-Session": "session-a", "x-profile-id": "p1" });

    expect(a).not.toBe(b);
    expect(a).toBe(aAgain);
    // Hashed, not spelled out, in a key any same-origin script can list.
    expect(a).not.toContain("session-a");
  });

  it("still partitions by profile within one session", async () => {
    await loadWorker("https://fetch.example/api");

    const p1 = await keyFor({ "X-Fetch-Session": "session-a", "x-profile-id": "p1" });
    const p2 = await keyFor({ "X-Fetch-Session": "session-a", "x-profile-id": "p2" });

    expect(p1).not.toBe(p2);
  });

  it("falls back to the bearer header for a request that carries one instead", async () => {
    await loadWorker("https://fetch.example/api");

    const one = await keyFor({ Authorization: "Bearer fs1_one", "x-profile-id": "p1" });
    const two = await keyFor({ Authorization: "Bearer fs1_two", "x-profile-id": "p1" });

    expect(one).not.toBe(two);
    expect(one).not.toContain("fs1_one");
  });
});

describe("poster cache keys", () => {
  const POSTER_CACHE = "poster-images-v1";
  const poster = (width: number) => `https://image.tmdb.org/t/p/w${width}/abc.jpg`;

  const posterKeyPlugin = (): CacheKeyPlugin => {
    const route = registeredRoutes.find(
      (r) => r.handler instanceof StrategyStub && r.handler.options.cacheName === POSTER_CACHE
    );
    const plugins = (route?.handler as StrategyStub | undefined)?.options.plugins ?? [];
    const plugin = plugins.find(
      (p): p is CacheKeyPlugin =>
        typeof (p as CacheKeyPlugin).cacheKeyWillBeUsed === "function"
    );
    if (!plugin) throw new Error("no cache-key plugin on the poster route");
    return plugin;
  };

  /** Puts a poster of this width in the cache, as a completed fetch would. */
  const alreadyCached = (width: number) => cacheNamed(POSTER_CACHE).set(poster(width), "bytes");

  const readKey = (url: string) => posterKeyPlugin().cacheKeyWillBeUsed({ request: { url }, mode: "read" });

  it("answers a narrow request from a wider poster that is already cached", async () => {
    // The point of the whole plugin: a title in a 342-wide grid slot whose
    // 500-wide card is already stored costs no second entry and no second
    // download. `maxEntries` counts URLs, so an entry saved is a title kept.
    await loadWorker("https://fetch.example/api");
    alreadyCached(500);

    await expect(readKey(poster(342))).resolves.toBe(poster(500));
  });

  it("prefers the narrowest cached variant that will do", async () => {
    await loadWorker("https://fetch.example/api");
    alreadyCached(500);
    alreadyCached(780);

    // Both would look right; the 500 costs a quarter of the decode.
    await expect(readKey(poster(342))).resolves.toBe(poster(500));
  });

  it("never answers from a narrower poster", async () => {
    // The failure mode a naive collapse-to-one-key has: cache the 28px history
    // thumbnail first and the shelf hero becomes a 92px image blown up to 304.
    await loadWorker("https://fetch.example/api");
    alreadyCached(92);

    await expect(readKey(poster(780))).resolves.toBe(poster(780));
  });

  it("does not reach past the width where a stand-in costs more than it saves", async () => {
    // 780 in a 92 slot is 90 KB and a full-size decode to draw a thumbnail.
    await loadWorker("https://fetch.example/api");
    alreadyCached(780);

    await expect(readKey(poster(92))).resolves.toBe(poster(92));
  });

  it("stores what it fetched under the width it fetched", async () => {
    // Writing a w92 response under a w342 key is the downgrade the read side
    // refuses to make; it must not arrive by the back door either.
    await loadWorker("https://fetch.example/api");
    alreadyCached(500);

    await expect(
      posterKeyPlugin().cacheKeyWillBeUsed({ request: { url: poster(342) }, mode: "write" })
    ).resolves.toBe(poster(342));
  });

  // #1085: the hero's `original` backdrop is the same picture as its w1280.
  it("treats a cached original as a wider rendition of the same picture", async () => {
    await loadWorker("https://fetch.example/api");
    const original = "https://image.tmdb.org/t/p/original/abc.jpg";
    cacheNamed(POSTER_CACHE).set(original, "bytes");

    await expect(readKey(poster(1280))).resolves.toBe(original);
    await expect(readKey(original)).resolves.toBe(original);
    // Past the reuse ratio, as for any other wide rendition.
    await expect(readKey(poster(780))).resolves.toBe(poster(780));
  });

  it("leaves artwork that isn't width-addressed alone", async () => {
    // RPDB serves one URL per image — there is no size segment to reason about.
    await loadWorker("https://fetch.example/api");
    const rpdb = "https://api.ratingposterdb.com/key/imdb/poster-default/tt1.jpg";

    await expect(readKey(rpdb)).resolves.toBe(rpdb);
  });
});

describe("writes made with no network", () => {
  const writeRoute = () => {
    const route = registeredRoutes.find((r) => r.method === "POST");
    if (!route) throw new Error("no write route registered");
    return { match: route.match, handler: route.handler as RouteHandler };
  };

  const writeQueue = () => {
    const queue = QueueStub.instances[0];
    if (!queue) throw new Error("no write queue created");
    return queue;
  };

  const post = (href: string) => ({
    url: new URL(href),
    request: { method: "POST", mode: "cors" as RequestMode, destination: "" as RequestDestination },
  });

  const offline = () =>
    vi.stubGlobal("fetch", vi.fn(async () => { throw new TypeError("Failed to fetch"); }));

  it("takes the watch writes, and only those", async () => {
    await loadWorker("https://fetch.example/api");
    const { match } = writeRoute();

    expect(match(post("https://fetch.example/api/watch"))).toBeTruthy();
    expect(match(post("https://fetch.example/api/series/tt1/season/2/episode/3/watch"))).toBeTruthy();
    expect(match(post("https://fetch.example/api/series/tt1/season/2/watch-all"))).toBeTruthy();

    // A queue is a promise to finish something later, which only suits a write
    // whose meaning doesn't decay. These are requests about the present.
    expect(match(post("https://fetch.example/api/lists"))).toBeFalsy();
    expect(match(post("https://fetch.example/api/settings/preferences"))).toBeFalsy();
    expect(match(post("https://fetch.example/api/checkin"))).toBeFalsy();
    // /watch/:id is a DELETE-and-PATCH route; nothing POSTs to it.
    expect(match(post("https://fetch.example/api/watch/evt_1"))).toBeFalsy();
  });

  it("holds a write for nothing until it knows where the API is", async () => {
    // Guessing wrong about a read costs a stale response. Guessing wrong here
    // means replaying someone's POST into an endpoint we were never sure of.
    await loadWorker(null);

    expect(writeRoute().match(post("https://fetch.example/api/watch"))).toBeFalsy();
  });

  it("passes a write straight through while the network is there", async () => {
    await loadWorker("https://fetch.example/api");
    vi.stubGlobal("fetch", vi.fn(async () => new Response("{}", { status: 201 })));

    const response = await writeRoute().handler({
      request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
    });

    expect(response.status).toBe(201);
    expect(writeQueue().entries).toHaveLength(0);
  });

  it("queues a write the network refused, and says so in a way the page can read", async () => {
    await loadWorker("https://fetch.example/api");
    offline();

    const response = await writeRoute().handler({
      request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
    });

    // 202 and not a rethrown failure: "held, and it will be sent" is a different
    // answer from "gone", and only this worker knows which just happened.
    expect(response.status).toBe(202);
    expect(response.headers.get("X-Fetch-Queued")).toBe("1");
    expect(writeQueue().entries).toHaveLength(1);
  });

  it("sends what it was holding when the page says the connection is back", async () => {
    // Chromium would fire its own sync event. Nothing else does — on iOS this
    // message is the only thing that ever drains the queue.
    await loadWorker("https://fetch.example/api");
    writeQueue().entries.push({
      request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
    });
    const fetched = vi.fn(async () => new Response("{}", { status: 201 }));
    vi.stubGlobal("fetch", fetched);

    await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

    expect(fetched).toHaveBeenCalledTimes(1);
    expect(writeQueue().entries).toHaveLength(0);
    // Those writes changed rows the read cache is holding stale copies of.
    expect(deletedCaches).toContain("api-runtime-v1");
    expect(notifiedClients).toContainEqual({ type: "QUEUED_WRITES_REPLAYED", replayed: 1, rejected: 0 });
  });

  it("puts a write back when the network is still down, and keeps the order", async () => {
    await loadWorker("https://fetch.example/api");
    const first = new Request("https://fetch.example/api/watch", { method: "POST", body: '{"n":1}' });
    const second = new Request("https://fetch.example/api/watch", { method: "POST", body: '{"n":2}' });
    writeQueue().entries.push({ request: first }, { request: second });
    offline();

    await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

    // Both still there, oldest first: the queue is ordered, and a later write
    // may depend on an earlier one.
    expect(writeQueue().entries.map((e) => e.request)).toEqual([first, second]);
    expect(notifiedClients).toHaveLength(0);
  });

  it("keeps a write the API was too broken to take", async () => {
    // A 5xx is neither an outage nor a refusal: the API is there and having a
    // bad time, and nothing about this write is wrong.
    await loadWorker("https://fetch.example/api");
    writeQueue().entries.push({
      request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
    });
    vi.stubGlobal("fetch", vi.fn(async () => new Response("boom", { status: 503 })));

    await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

    expect(writeQueue().entries).toHaveLength(1);
    expect(notifiedClients).toHaveLength(0);
  });

  it("keeps a write the API rate-limited, which is the burst's own doing", async () => {
    // A reconnect sends the whole queue at once and the API is globally rate
    // limited, so a 429 on a later entry is this drain's most likely non-ok
    // answer. Dropping it would delete a watch the user was told was saved.
    await loadWorker("https://fetch.example/api");
    const request = new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" });
    writeQueue().entries.push({ request });
    vi.stubGlobal("fetch", vi.fn(async () => new Response("slow down", { status: 429 })));

    await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

    expect(writeQueue().entries).toEqual([{ request }]);
    expect(notifiedClients).toHaveLength(0);
  });

  it("keeps a write the peer asked us to send again later", async () => {
    // 408 and 425 are the two that no status-class test catches.
    await loadWorker("https://fetch.example/api");
    for (const status of [408, 425]) {
      writeQueue().entries.push({
        request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
      });
      vi.stubGlobal("fetch", vi.fn(async () => new Response("later", { status })));

      await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

      expect(writeQueue().entries, `status ${status}`).toHaveLength(1);
      writeQueue().entries.length = 0;
    }
  });

  it("runs one drain at a time, however many callers ask for one", async () => {
    // The sync event, this message and workbox's startup replay are three
    // callers. Two interleaving their shift/unshift pairs is how a queue that
    // exists to preserve order stops preserving it.
    await loadWorker("https://fetch.example/api");
    for (const n of [1, 2, 3]) {
      writeQueue().entries.push({
        request: new Request("https://fetch.example/api/watch", { method: "POST", body: `{"n":${n}}` }),
      });
    }
    let inFlight = 0;
    let overlapped = false;
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => {
        inFlight += 1;
        if (inFlight > 1) overlapped = true;
        await Promise.resolve();
        inFlight -= 1;
        return new Response("{}", { status: 201 });
      })
    );

    await Promise.all([
      sendToWorker({ type: "REPLAY_QUEUED_WRITES" }),
      sendToWorker({ type: "REPLAY_QUEUED_WRITES" }),
    ]);

    expect(overlapped).toBe(false);
    expect(writeQueue().entries).toHaveLength(0);
    // One announcement for the one drain, not one per caller.
    expect(notifiedClients).toEqual([{ type: "QUEUED_WRITES_REPLAYED", replayed: 3, rejected: 0 }]);
  });

  it("drops a write the server refused rather than replaying it forever", async () => {
    // The request reached the API and the API said no. Re-sending it on every
    // future sync would never produce a different answer — but the user was
    // told it was saved, so the count goes back to the page to be shown.
    await loadWorker("https://fetch.example/api");
    writeQueue().entries.push({
      request: new Request("https://fetch.example/api/watch", { method: "POST", body: "{}" }),
    });
    vi.stubGlobal("fetch", vi.fn(async () => new Response('{"error":"nope"}', { status: 400 })));

    await sendToWorker({ type: "REPLAY_QUEUED_WRITES" });

    expect(writeQueue().entries).toHaveLength(0);
    expect(notifiedClients).toContainEqual({ type: "QUEUED_WRITES_REPLAYED", replayed: 0, rejected: 1 });
  });
});

describe("tapping a notification", () => {
  type WindowStub = {
    url: string;
    focus: ReturnType<typeof vi.fn>;
    navigate: ReturnType<typeof vi.fn>;
  };

  const origin = () => self.location.origin;

  const windowAt = (path: string, { controlled = true } = {}): WindowStub => {
    const client: WindowStub = {
      url: `${origin()}${path}`,
      focus: vi.fn(async () => client),
      navigate: vi.fn(async (href: string) => {
        if (!controlled) throw new TypeError("not controlled by this worker");
        client.url = href;
        return client;
      }),
    };
    return client;
  };

  /** Loads the worker with these windows open, then taps a push for `url`. */
  const tap = async (url: string | undefined, windows: WindowStub[]) => {
    await loadWorker("https://fetch.example/api");
    const openWindow = vi.fn(async () => null);
    vi.stubGlobal("clients", { matchAll: async () => windows, openWindow });
    const close = vi.fn();
    const waits: Promise<unknown>[] = [];
    for (const listener of notificationClickListeners) {
      listener({ notification: { data: url === undefined ? {} : { url }, close }, waitUntil: (p) => waits.push(p) });
    }
    await Promise.all(waits);
    expect(close).toHaveBeenCalled();
    return openWindow;
  };

  it("navigates the open app to the page rather than opening a second window", async () => {
    // The old `client.url.includes("/calendar")` test failed against an app
    // open on "/", and a second window opened.
    const app = windowAt("/");
    const openWindow = await tap("/calendar", [app]);

    expect(app.focus).toHaveBeenCalled();
    expect(app.navigate).toHaveBeenCalledWith(`${origin()}/calendar`);
    expect(openWindow).not.toHaveBeenCalled();
  });

  it("navigates to the Shelf too, which every URL used to 'include'", async () => {
    const app = windowAt("/settings");
    const openWindow = await tap("/", [app]);

    expect(app.navigate).toHaveBeenCalledWith(`${origin()}/`);
    expect(openWindow).not.toHaveBeenCalled();
  });

  it("only focuses a window already on the page", async () => {
    const elsewhere = windowAt("/");
    const there = windowAt("/calendar");
    const openWindow = await tap("/calendar", [elsewhere, there]);

    expect(there.focus).toHaveBeenCalled();
    expect(there.navigate).not.toHaveBeenCalled();
    expect(elsewhere.focus).not.toHaveBeenCalled();
    expect(openWindow).not.toHaveBeenCalled();
  });

  it("still navigates the open window when the browser refuses to focus it", async () => {
    const app = windowAt("/");
    app.focus.mockRejectedValue(new Error("not allowed to focus"));
    const openWindow = await tap("/calendar", [app]);

    expect(app.navigate).toHaveBeenCalledWith(`${origin()}/calendar`);
    expect(openWindow).not.toHaveBeenCalled();
  });

  it("opens a window when the app has none", async () => {
    const openWindow = await tap("/calendar", []);
    expect(openWindow).toHaveBeenCalledWith(`${origin()}/calendar`);
  });

  it("opens a window when the open one cannot be navigated", async () => {
    // `navigate` rejects for a window the worker does not control.
    const app = windowAt("/", { controlled: false });
    const openWindow = await tap("/calendar", [app]);
    expect(openWindow).toHaveBeenCalledWith(`${origin()}/calendar`);
  });

  it("opens the Shelf for a push with no address", async () => {
    const app = windowAt("/lists");
    await tap(undefined, [app]);
    expect(app.navigate).toHaveBeenCalledWith(`${origin()}/`);
  });
});
