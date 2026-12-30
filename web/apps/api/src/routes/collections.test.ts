import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { P2002, recordNotFound } from "../lib/test-fixtures/prisma-errors.js";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const LIST_ID = "44444444-4444-4444-8444-444444444444";
const headers = { "x-profile-id": PROFILE_ID };

const prismaMock = {
  profile: { findUnique: vi.fn(), findMany: vi.fn() },
  helpSession: { findFirst: vi.fn() },
  profileCollections: { findUnique: vi.fn(), upsert: vi.fn(), create: vi.fn(), update: vi.fn(), updateMany: vi.fn() },
  list: { findFirst: vi.fn(), findMany: vi.fn() },
};
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const listMetas = vi.fn();
const tmdbPage = vi.fn();
vi.mock("../lib/stremio-helpers.js", () => ({
  getCustomListMetas: listMetas,
  buildMetasFromIds: vi.fn(),
}));
const tmdbEntities = vi.fn();
const tmdbRegionProviders = vi.fn();
vi.mock("../lib/tmdb-client.js", () => ({
  getTmdb: async () => ({
    collectionSourcePage: tmdbPage,
    searchEntities: tmdbEntities,
    regionWatchProviders: tmdbRegionProviders,
    getLanguage: () => "en-US",
  }),
}));
const ensureFresh = vi.fn();
vi.mock("../lib/smart-lists.js", () => ({ ensureFresh: (...args: unknown[]) => ensureFresh(...args) }));
vi.mock("../lib/trakt-client.js", () => ({ isTraktConnected: async () => false, getTraktClient: vi.fn() }));
vi.mock("../lib/integration-owner.js", () => ({
  outboundScopeForProfile: async () => ({ allowPrivateNetwork: false }),
  ownerForRequest: async () => "account-1",
}));
const regionSetting = vi.fn();
vi.mock("../lib/settings.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/settings.js")>()),
  getRegionSetting: (...args: unknown[]) => regionSetting(...args),
}));

// The addon's side of the conversation: what the server fetched, and what it answers.
const guardedFetch = vi.fn();
vi.mock("../lib/ssrf.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/ssrf.js")>()),
  guardedFetch: (...args: unknown[]) => guardedFetch(...args),
}));
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

const buildApp = (): Promise<FastifyInstance> => buildRouteApp(() => import("./collections.js"));

const collection = {
  id: "c1",
  title: "Family",
  folders: [{ id: "f1", title: "Movie night", sources: [{ provider: "fetch", listId: LIST_ID, mediaType: "MOVIE" }] }],
};

describe("collections routes", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: null });
    prismaMock.list.findMany.mockResolvedValue([]);
  });

  it("answers an empty list for a profile that has none", async () => {
    prismaMock.profileCollections.findUnique.mockResolvedValue(null);
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/collections", headers });

    expect(response.json()).toEqual({ collections: [], updatedAt: null, version: 0 });
    expect(response.headers.etag).toBe('"0"');
  });

  // #997: the TV titles the row with the source's name, so it is the list's name now.
  it("names a website list's source after the list as it is now, keeping the stored version", async () => {
    const stored = {
      ...collection,
      folders: [
        {
          id: "f1",
          title: "Movie night",
          sources: [
            { provider: "fetch", listId: LIST_ID, title: "Old name", mediaType: "MOVIE" },
            { provider: "addon", addonId: "a", type: "movie", catalogId: "top", title: "Popular" },
          ],
        },
      ],
    };
    prismaMock.profileCollections.findUnique.mockResolvedValue({
      collections: [stored],
      version: 3,
      updatedAt: new Date("2026-11-01T00:00:00Z"),
    });
    prismaMock.list.findMany.mockResolvedValue([{ id: LIST_ID, name: "New name" }]);
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/collections", headers });

    const sources = response.json().collections[0].folders[0].sources;
    expect(sources[0]).toEqual({ provider: "fetch", listId: LIST_ID, title: "New name", mediaType: "MOVIE" });
    expect(sources[1].title).toBe("Popular");
    expect(response.json().version).toBe(3);
    // Only this profile's lists name a source.
    expect(prismaMock.list.findMany).toHaveBeenCalledWith(
      expect.objectContaining({ where: { id: { in: [LIST_ID] }, profileId: PROFILE_ID } })
    );
  });

  it("keeps the stored name of a source whose list is gone", async () => {
    const stored = {
      ...collection,
      folders: [{ id: "f1", title: "Movie night", sources: [{ provider: "fetch", listId: LIST_ID, title: "Old name" }] }],
    };
    prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [stored], version: 3, updatedAt: new Date() });
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/collections", headers });

    expect(response.json().collections).toEqual([stored]);
  });

  it("replaces the whole list and stores it as sent", async () => {
    prismaMock.profileCollections.upsert.mockResolvedValue({ version: 4 });
    const app = await buildApp();

    const response = await app.inject({ method: "PUT", url: "/collections", headers, payload: { collections: [collection] } });

    expect(response.statusCode).toBe(200);
    expect(response.json().collections).toEqual([collection]);
    expect(response.json().version).toBe(4);
    expect(prismaMock.profileCollections.upsert).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { profileId: PROFILE_ID },
        update: { collections: [collection], updatedAt: expect.any(Date), version: { increment: 1 } },
      })
    );
  });

  describe("with the older baseUpdatedAt guard", () => {
    const put = async (baseUpdatedAt: unknown, collections: unknown[] = []) =>
      (await buildApp()).inject({ method: "PUT", url: "/collections", headers, payload: { collections, baseUpdatedAt } });

    it("refuses to overwrite a newer save, checking and writing in one statement", async () => {
      prismaMock.profileCollections.update.mockRejectedValue(recordNotFound());
      prismaMock.profileCollections.findUnique.mockResolvedValue({
        collections: [collection],
        updatedAt: new Date("2026-10-26T10:00:00Z"),
        version: 4,
      });

      const response = await put("2026-10-25T10:00:00.000Z");

      expect(response.statusCode).toBe(409);
      expect(response.json()).toMatchObject({ code: "collections_conflict", updatedAt: "2026-10-26T10:00:00.000Z", version: 4 });
      expect(prismaMock.profileCollections.update).toHaveBeenCalledWith(
        expect.objectContaining({ where: { profileId: PROFILE_ID, updatedAt: new Date("2026-10-25T10:00:00.000Z") } })
      );
      expect(prismaMock.profileCollections.upsert).not.toHaveBeenCalled();
    });

    it("saves the next version while the stamp is still the stored one", async () => {
      prismaMock.profileCollections.update.mockResolvedValue({ version: 5 });

      const response = await put("2026-10-26T10:00:00.000Z", [collection]);

      expect(response.statusCode).toBe(200);
      expect(response.json()).toMatchObject({ collections: [collection], version: 5 });
      expect(prismaMock.profileCollections.update).toHaveBeenCalledWith({
        where: { profileId: PROFILE_ID, updatedAt: new Date("2026-10-26T10:00:00.000Z") },
        data: { collections: [collection], updatedAt: expect.any(Date), version: { increment: 1 } },
        select: { version: true },
      });
      expect(prismaMock.profileCollections.findUnique).not.toHaveBeenCalled();
    });

    it("creates the first save for a null stamp, and refuses a second one", async () => {
      prismaMock.profileCollections.create.mockResolvedValueOnce({});
      expect((await put(null)).json().version).toBe(1);

      prismaMock.profileCollections.create.mockRejectedValueOnce(P2002);
      prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [], updatedAt: new Date(), version: 1 });
      expect((await put(null)).statusCode).toBe(409);
    });

    it("rejects a stamp that isn't a date", async () => {
      expect((await put("yesterday")).statusCode).toBe(400);
    });
  });

  describe("with If-Match", () => {
    const put = async (ifMatch: string, collections: unknown[] = [collection]) =>
      (await buildApp()).inject({
        method: "PUT",
        url: "/collections",
        headers: { ...headers, "if-match": ifMatch },
        payload: { collections },
      });

    it("saves the next version when the one named is still stored", async () => {
      prismaMock.profileCollections.updateMany.mockResolvedValue({ count: 1 });

      const response = await put('"3"');

      expect(response.statusCode).toBe(200);
      expect(response.json().version).toBe(4);
      expect(response.headers.etag).toBe('"4"');
      expect(prismaMock.profileCollections.updateMany).toHaveBeenCalledWith({
        where: { profileId: PROFILE_ID, version: 3 },
        data: { collections: [collection], updatedAt: expect.any(Date), version: 4 },
      });
      expect(prismaMock.profileCollections.upsert).not.toHaveBeenCalled();
    });

    it("answers 412 with what is stored when another device saved first", async () => {
      // TV B, still on version 3, pushes its whole list after TV A saved version 4.
      prismaMock.profileCollections.updateMany.mockResolvedValue({ count: 0 });
      prismaMock.profileCollections.findUnique.mockResolvedValue({
        collections: [collection],
        updatedAt: new Date("2026-10-26T10:00:00Z"),
        version: 4,
      });

      const response = await put('"3"', []);

      expect(response.statusCode).toBe(412);
      expect(response.headers.etag).toBe('"4"');
      expect(response.json()).toMatchObject({ code: "version_conflict", version: 4, collections: [collection] });
    });

    it("creates the first version for \"0\", and refuses a second first save", async () => {
      prismaMock.profileCollections.create.mockResolvedValueOnce({});
      expect((await put('"0"')).json().version).toBe(1);

      prismaMock.profileCollections.create.mockRejectedValueOnce(P2002);
      prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [], updatedAt: new Date(), version: 1 });
      expect((await put('"0"')).statusCode).toBe(412);
    });

    it("rejects a header that isn't a version", async () => {
      expect((await put("*")).statusCode).toBe(400);
    });
  });

  it("rejects an invalid document", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "PUT", url: "/collections", headers, payload: { collections: [{ id: "x" }] } });
    expect(response.statusCode).toBe(400);
  });

  describe("POST /collections/preview", () => {
    it("previews one of the profile's own lists", async () => {
      prismaMock.list.findFirst.mockResolvedValue({ id: LIST_ID });
      listMetas.mockResolvedValue([{ id: "tt1", type: "movie", name: "Up" }]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "fetch", listId: LIST_ID, mediaType: "MOVIE" } },
      });

      expect(response.json()).toEqual({ metas: [{ id: "tt1", type: "movie", name: "Up" }] });
      expect(prismaMock.list.findFirst).toHaveBeenCalledWith({ where: { id: LIST_ID, profileId: PROFILE_ID }, select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true } });
      expect(listMetas).toHaveBeenCalledWith(LIST_ID, "movie", 20, 0, undefined);
    });

    // #1398 review: a smart list's preview is of its titles as of today.
    it("refreshes a stale smart list before previewing it", async () => {
      const list = { id: LIST_ID, kind: "smart", sortMode: "manual", rulesResolvedAt: null };
      prismaMock.list.findFirst.mockResolvedValue(list);
      listMetas.mockResolvedValue([]);
      const app = await buildApp();

      await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "fetch", listId: LIST_ID, mediaType: "MOVIE" } },
      });

      expect(ensureFresh).toHaveBeenCalledWith(list, expect.anything());
      expect(ensureFresh.mock.invocationCallOrder[0]).toBeLessThan(listMetas.mock.invocationCallOrder.at(-1)!);
    });

    it("won't preview another profile's list", async () => {
      prismaMock.list.findFirst.mockResolvedValue(null);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "fetch", listId: LIST_ID } },
      });

      expect(response.statusCode).toBe(404);
    });

    it("previews a TMDB discover source", async () => {
      tmdbPage.mockResolvedValue([
        { imdbId: "tt2", type: "movie", name: "Heat", poster: null, year: 1995, description: null, genres: [], rating: 8 },
      ]);
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "tmdb", tmdbSourceType: "DISCOVER", mediaType: "MOVIE", filters: { year: 1995 } } },
      });

      expect(response.json().metas).toEqual([{ id: "tt2", type: "movie", name: "Heat", year: 1995, genres: [], rating: 8 }]);
      expect(tmdbPage).toHaveBeenCalledWith(expect.objectContaining({ sourceType: "DISCOVER", filters: { year: 1995 } }));
    });

    it("says when Trakt isn't connected", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "trakt", traktListId: 9 } },
      });
      expect(response.statusCode).toBe(409);
    });

    it("asks for the addon's address when the source has none", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: { source: { provider: "addon", addonId: "a", type: "movie", catalogId: "top" } },
      });
      expect(response.statusCode).toBe(422);
      expect(response.json().code).toBe("addon_url_required");
      expect(guardedFetch).not.toHaveBeenCalled();
    });

    it("reads an addon catalog itself, so the browser's CSP doesn't stand in the way", async () => {
      guardedFetch.mockResolvedValue(
        json({
          metas: [
            { id: "tt1", type: "movie", name: "Up", poster: "https://images.metahub.space/poster/tt1.jpg" },
            { id: "tt2", name: "No type", poster: "javascript:alert(1)" },
            { name: "No id" },
          ],
        })
      );
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: {
          source: {
            provider: "addon",
            addonId: "a",
            addonUrl: "https://addon.example/key=secret",
            type: "movie",
            catalogId: "top",
            genre: "Sci-Fi",
          },
        },
      });

      expect(response.statusCode).toBe(200);
      expect(guardedFetch).toHaveBeenCalledWith(
        "https://addon.example/key=secret/catalog/movie/top/genre=Sci-Fi.json",
        { allowPrivateNetwork: false },
        expect.any(Object)
      );
      expect(response.json().metas).toEqual([
        { id: "tt1", type: "movie", name: "Up", poster: "https://images.metahub.space/poster/tt1.jpg" },
        { id: "tt2", type: "movie", name: "No type" },
      ]);
    });

    it("says the addon didn't answer, without repeating its address", async () => {
      guardedFetch.mockRejectedValue(new Error("connect ECONNREFUSED"));
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/preview",
        headers,
        payload: {
          source: { provider: "addon", addonId: "a", addonUrl: "https://addon.example/key=secret", type: "movie", catalogId: "top" },
        },
      });

      expect(response.statusCode).toBe(502);
      expect(response.body).not.toContain("secret");
    });
  });

  describe("POST /collections/addon-manifest", () => {
    it("reads the manifest server-side and hands back its catalogs and base address", async () => {
      guardedFetch.mockResolvedValue(
        json({
          id: "org.example",
          name: "Example",
          version: "1.0.0",
          resources: ["catalog"],
          catalogs: [{ type: "movie", id: "top", name: "Top" }],
        })
      );
      const app = await buildApp();

      const response = await app.inject({
        method: "POST",
        url: "/collections/addon-manifest",
        headers,
        payload: { manifestUrl: "stremio://addon.example/cfg/manifest.json" },
      });

      expect(response.statusCode).toBe(200);
      expect(guardedFetch.mock.calls[0]![0]).toBe("https://addon.example/cfg/manifest.json");
      expect(response.json()).toEqual({
        manifest: {
          id: "org.example",
          name: "Example",
          transportUrl: "https://addon.example/cfg",
          catalogs: [{ type: "movie", id: "top", name: "Top" }],
        },
      });
    });

    it("refuses something that isn't an http(s) address", async () => {
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/collections/addon-manifest",
        headers,
        payload: { manifestUrl: "file:///etc/passwd" },
      });
      expect(response.statusCode).toBe(400);
      expect(guardedFetch).not.toHaveBeenCalled();
    });

    it("refuses no address, or one that isn't a string, before fetching", async () => {
      const app = await buildApp();
      const url = "/collections/addon-manifest";

      const none = await app.inject({ method: "POST", url, headers });
      const numeric = await app.inject({ method: "POST", url, headers, payload: { manifestUrl: 5 } });

      expect(none.json()).toEqual({
        error: "That isn't an addon address. It should start with https:// (or stremio://).",
      });
      expect(numeric.statusCode).toBe(400);
      expect(numeric.json()).toEqual({ error: "manifestUrl must be a string" });
      expect(guardedFetch).not.toHaveBeenCalled();
    });

    it("passes on a blocked address as a refusal", async () => {
      guardedFetch.mockResolvedValue(null);
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/collections/addon-manifest",
        headers,
        payload: { manifestUrl: "http://169.254.169.254/manifest.json" },
      });
      expect(response.statusCode).toBe(400);
      expect(response.json().code).toBe("manifest_invalid");
    });
  });

  describe("POST /collections/badge-pack", () => {
    it("fetches the pack server-side and hands back its text", async () => {
      const pack = { filters: [{ name: "4K", pattern: "2160p" }] };
      guardedFetch.mockResolvedValue(json(pack));
      const app = await buildApp();
      const response = await app.inject({
        method: "POST",
        url: "/collections/badge-pack",
        headers,
        payload: { url: " https://example.com/badges.json#top " },
      });
      expect(response.statusCode).toBe(200);
      expect(guardedFetch.mock.calls[0]![0]).toBe("https://example.com/badges.json");
      expect(response.json()).toEqual({ url: "https://example.com/badges.json", body: JSON.stringify(pack) });
    });

    it("refuses an address that isn't http(s), without fetching", async () => {
      const app = await buildApp();
      const response = await app.inject({ method: "POST", url: "/collections/badge-pack", headers, payload: { url: "file:///etc/passwd" } });
      expect(response.statusCode).toBe(400);
      expect(guardedFetch).not.toHaveBeenCalled();
    });

    it("passes on a blocked address, and a body that isn't a pack, as refusals", async () => {
      guardedFetch.mockResolvedValue(null);
      const app = await buildApp();
      const blocked = await app.inject({ method: "POST", url: "/collections/badge-pack", headers, payload: { url: "http://169.254.169.254/x" } });
      expect(blocked.statusCode).toBe(400);
      expect(blocked.json().code).toBe("badge_pack_invalid");

      guardedFetch.mockResolvedValue(json([1, 2]));
      const notPack = await app.inject({ method: "POST", url: "/collections/badge-pack", headers, payload: { url: "https://example.com/x.json" } });
      expect(notPack.statusCode).toBe(400);
      expect(notPack.json().error).not.toContain("example.com");
    });
  });

  it("searches TMDB people, studios and collections by name for the builder", async () => {
    tmdbEntities.mockResolvedValue([{ id: 525, name: "Christopher Nolan", image: null, detail: "Directing" }]);
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/collections/tmdb-search?kind=person&q=nolan", headers });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ results: [{ id: 525, name: "Christopher Nolan", image: null, detail: "Directing" }] });
    expect(tmdbEntities).toHaveBeenCalledWith("person", "nolan");
  });

  it("refuses an entity search with an unknown kind or no query", async () => {
    const app = await buildApp();

    const badKind = await app.inject({ method: "GET", url: "/collections/tmdb-search?kind=network&q=hbo", headers });
    const noQuery = await app.inject({ method: "GET", url: "/collections/tmdb-search?kind=company&q=%20", headers });

    expect(badKind.statusCode).toBe(400);
    expect(badKind.json().error).toMatch(/^kind must be one of: /);
    expect(noQuery.statusCode).toBe(400);
    expect(noQuery.json()).toEqual({ error: "q is required (at most 100 characters)" });
    expect(tmdbEntities).not.toHaveBeenCalled();
  });

  it("refuses a missing kind, and a watch-provider list for an unknown type, with the same sentences", async () => {
    const app = await buildApp();

    const noKind = await app.inject({ method: "GET", url: "/collections/tmdb-search?q=hbo", headers });
    const badType = await app.inject({ method: "GET", url: "/collections/watch-providers?type=series", headers });
    const noType = await app.inject({ method: "GET", url: "/collections/watch-providers", headers });

    expect(noKind.json().error).toMatch(/^kind must be one of: /);
    expect(badType.json()).toEqual({ error: "type must be one of: movie, tv" });
    expect(noType.json()).toEqual({ error: "type must be one of: movie, tv" });
  });

  it("searches TMDB keywords by name", async () => {
    tmdbEntities.mockResolvedValue([{ id: 9715, name: "superhero", image: null, detail: null }]);
    const app = await buildApp();

    const response = await app.inject({ method: "GET", url: "/collections/tmdb-search?kind=keyword&q=superhero", headers });

    expect(response.statusCode).toBe(200);
    expect(response.json().results).toEqual([{ id: 9715, name: "superhero", image: null, detail: null }]);
    expect(tmdbEntities).toHaveBeenCalledWith("keyword", "superhero");
  });

  describe("watch providers", () => {
    const providers = [{ id: 8, name: "Netflix", logo: "https://image.tmdb.org/t/p/w92/n.jpg" }];

    it("lists the account region's services and keeps them for the next ask", async () => {
      // A region no other test uses, so the module-level cache starts empty for it.
      regionSetting.mockResolvedValue("SE");
      tmdbRegionProviders.mockResolvedValue(providers);
      const app = await buildApp();

      const first = await app.inject({ method: "GET", url: "/collections/watch-providers?type=tv", headers });
      const second = await app.inject({ method: "GET", url: "/collections/watch-providers?type=tv", headers });

      expect(first.statusCode).toBe(200);
      expect(first.json()).toEqual({ region: "SE", providers });
      expect(second.json()).toEqual({ region: "SE", providers });
      expect(regionSetting).toHaveBeenCalledWith("account-1");
      expect(tmdbRegionProviders).toHaveBeenCalledTimes(1);
      expect(tmdbRegionProviders).toHaveBeenCalledWith("tv", "SE");
    });

    it("keeps each media type and region apart", async () => {
      regionSetting.mockResolvedValueOnce("NO").mockResolvedValueOnce("NO").mockResolvedValueOnce("DK");
      tmdbRegionProviders.mockResolvedValue(providers);
      const app = await buildApp();

      await app.inject({ method: "GET", url: "/collections/watch-providers?type=movie", headers });
      await app.inject({ method: "GET", url: "/collections/watch-providers?type=tv", headers });
      await app.inject({ method: "GET", url: "/collections/watch-providers?type=movie", headers });

      expect(tmdbRegionProviders.mock.calls).toEqual([["movie", "NO"], ["tv", "NO"], ["movie", "DK"]]);
    });

    it("refuses an unknown type and answers 502 when TMDB fails, keeping nothing", async () => {
      regionSetting.mockResolvedValue("FI");
      tmdbRegionProviders.mockRejectedValueOnce(new Error("boom")).mockResolvedValueOnce(providers);
      const app = await buildApp();

      const badType = await app.inject({ method: "GET", url: "/collections/watch-providers?type=series", headers });
      const failed = await app.inject({ method: "GET", url: "/collections/watch-providers?type=movie", headers });
      const retried = await app.inject({ method: "GET", url: "/collections/watch-providers?type=movie", headers });

      expect(badType.statusCode).toBe(400);
      expect(failed.statusCode).toBe(502);
      expect(retried.json()).toEqual({ region: "FI", providers });
    });
  });
});

describe("one profile's Home folders, named in the path", () => {
  const KIDS_ID = "22222222-2222-4222-8222-222222222222";
  const buildProfileApp = (): Promise<FastifyInstance> =>
    buildRouteApp(async () => ({ default: (await import("./collections.js")).profileCollectionsRoutes }));

  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.profile.findUnique.mockImplementation(async ({ where }: { where: { id: string } }) =>
      where.id === KIDS_ID ? { id: KIDS_ID, pinHash: null, accountId: null } : null
    );
  });

  it("reads that profile's folders and its own lists, whoever the request is open as", async () => {
    prismaMock.profileCollections.findUnique.mockResolvedValue({ collections: [], version: 2, updatedAt: new Date("2026-12-01T00:00:00Z") });
    prismaMock.list.findMany.mockResolvedValue([{ id: LIST_ID, name: "Cartoons", kind: "custom", _count: { items: 4 } }]);
    const app = await buildProfileApp();

    const response = await app.inject({ method: "GET", url: `/profiles/${KIDS_ID}/collections`, headers });

    expect(response.statusCode).toBe(200);
    expect(response.json()).toMatchObject({ collections: [], version: 2, lists: [{ id: LIST_ID, name: "Cartoons", kind: "custom", itemCount: 4 }] });
    expect(prismaMock.profileCollections.findUnique).toHaveBeenCalledWith(expect.objectContaining({ where: { profileId: KIDS_ID } }));
    expect(prismaMock.list.findMany).toHaveBeenCalledWith(expect.objectContaining({ where: expect.objectContaining({ profileId: KIDS_ID }) }));
  });

  it("saves to that profile with the same version check", async () => {
    prismaMock.profileCollections.updateMany.mockResolvedValue({ count: 1 });
    const app = await buildProfileApp();

    const response = await app.inject({
      method: "PUT",
      url: `/profiles/${KIDS_ID}/collections`,
      headers: { ...headers, "if-match": '"2"' },
      payload: { collections: [collection] },
    });

    expect(response.statusCode).toBe(200);
    expect(response.json().version).toBe(3);
    expect(prismaMock.profileCollections.updateMany).toHaveBeenCalledWith(expect.objectContaining({ where: { profileId: KIDS_ID, version: 2 } }));
  });

  it("isn't for a helper: a folder can carry an addon's address", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue({ id: "help" });
    prismaMock.profile.findUnique.mockResolvedValue({ id: KIDS_ID, pinHash: null, accountId: "owner" });
    const app = await buildRouteApp(
      async () => ({ default: (await import("./collections.js")).profileCollectionsRoutes }),
      {},
      { kind: "session", sessionId: "s", accountId: "helper", isAdmin: false }
    );
    const url = `/profiles/${KIDS_ID}/collections`;

    const read = await app.inject({ method: "GET", url });
    expect(read.statusCode).toBe(403);
    expect(read.json().code).toBe("help_session");
    expect((await app.inject({ method: "PUT", url, payload: { collections: [] } })).statusCode).toBe(403);
    expect(prismaMock.profileCollections.findUnique).not.toHaveBeenCalled();
  });

  it("answers 404 for a profile that isn't there", async () => {
    const app = await buildProfileApp();
    const response = await app.inject({ method: "GET", url: `/profiles/${PROFILE_ID}/collections`, headers });
    expect(response.statusCode).toBe(404);
  });
});
