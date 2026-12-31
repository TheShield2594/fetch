import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";

const kv = new Map<string, string>();
vi.mock("./prisma.js", () => ({
  prisma: {
    kV: {
      findUnique: vi.fn(async ({ where }: { where: { key: string } }) =>
        kv.has(where.key) ? { key: where.key, value: kv.get(where.key)! } : null
      ),
      upsert: vi.fn(async ({ where, create }: { where: { key: string }; create: { value: string } }) => {
        kv.set(where.key, create.value);
        return {};
      }),
      deleteMany: vi.fn(async ({ where }: { where: { key: string } }) => {
        kv.delete(where.key);
        return { count: 1 };
      }),
    },
  },
}));

// The details as stored, which changeConnectionDetails reads and rewrites under its lock.
const storedDetails = new Map<string, Record<string, unknown>>();
const connections = {
  saveConnection: vi.fn(),
  getConnection: vi.fn<(...args: unknown[]) => Promise<unknown>>(async () => null),
  changeConnectionDetails: vi.fn(
    async (id: string, change: (current: Record<string, unknown>) => Record<string, unknown> | null) => {
      const current = storedDetails.get(id);
      if (!current) return null;
      const next = change(current);
      if (next) storedDetails.set(id, next);
      return next ?? current;
    }
  ),
  listConnections: vi.fn<(provider: string) => Promise<unknown[]>>(async () => []),
  listProfileConnections: vi.fn<(profileId: string, provider: string) => Promise<unknown[]>>(async () => []),
  getProfileConnectionById: vi.fn(),
  deleteConnectionById: vi.fn(),
  updateConnectionState: vi.fn(),
};
vi.mock("./connections.js", () => connections);

// guardedFetch's connection pinning goes through undici's own fetch; here it
// keeps the real address check and sends what passes to the stubbed global fetch.
vi.mock("./ssrf.js", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./ssrf.js")>();
  return {
    ...actual,
    guardedFetch: async (url: string, scope: { allowPrivateNetwork: boolean }, init: RequestInit) =>
      (await actual.resolveAiProviderUrl(url, undefined, scope)) ? fetch(url, { ...init, redirect: "error" }) : null,
  };
});

const scope = { allowPrivateNetwork: true };
vi.mock("./integration-owner.js", () => ({ outboundScopeForProfile: async () => scope }));

const importTrackerItems = vi.fn(async () => ({ movies: 1, episodes: 1, watchlist: 0, skipped: 0 }));
vi.mock("./tracker-import.js", () => ({ importTrackerItems: (...a: unknown[]) => importTrackerItems(...(a as [])) }));
const importPlaybackProgress = vi.fn(async () => 1);
vi.mock("./playback.js", () => ({ importPlaybackProgress: (...a: unknown[]) => importPlaybackProgress(...(a as [])) }));

const logger = { warn: vi.fn(), info: vi.fn(), error: vi.fn(), debug: vi.fn() } as unknown as FastifyBaseLogger;
const PROFILE = "11111111-1111-4111-8111-111111111111";
// IP literals, so the address check never needs DNS.
const LAN = "http://192.168.1.5:32400";
const PUBLIC = "http://93.184.215.14:32400";

const fetchMock = vi.fn();
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const urlOf = (index: number) => new URL((fetchMock.mock.calls[index] as [string])[0]);
const initOf = (index: number) => (fetchMock.mock.calls[index] as [string, RequestInit])[1];

const servers = await import("./media-servers.js");

/** Syncs a connection whose details are as stored. */
const sync = (connection: { id: string; details: Record<string, unknown> }) => {
  storedDetails.set(connection.id, { ...connection.details });
  return servers.syncMediaServer(connection as never, logger);
};

beforeEach(() => {
  vi.clearAllMocks();
  kv.clear();
  storedDetails.clear();
  scope.allowPrivateNetwork = true;
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => vi.unstubAllGlobals());

describe("Plex sign-in", () => {
  const RESOURCES = [
    {
      name: "Basement",
      provides: "server",
      clientIdentifier: "srv-1",
      accessToken: "server-token",
      productVersion: "1.40.0.1",
      connections: [
        { uri: PUBLIC, local: false },
        { uri: LAN, local: true },
      ],
    },
    { name: "Phone", provides: "player", clientIdentifier: "phone" },
  ];

  const route = (handlers: Record<string, () => Response>) =>
    fetchMock.mockImplementation(async (input: string) => {
      const url = new URL(input);
      const handler = Object.entries(handlers).find(([key]) => `${url.origin}${url.pathname}`.endsWith(key));
      if (!handler) throw new Error(`unexpected ${url}`);
      return handler[1]();
    });

  it("asks plex.tv for a link code with this profile's client identity", async () => {
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });

    const link = await servers.startPlexLink(PROFILE);

    expect(link).toMatchObject({ code: "ABCD", linkUrl: "https://plex.tv/link" });
    expect(initOf(0).headers).toMatchObject({ "X-Plex-Product": "Fetch", "X-Plex-Client-Identifier": expect.any(String) });
  });

  it("saves each reachable server, preferring its local address, once the code is entered", async () => {
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });
    await servers.startPlexLink(PROFILE);
    route({
      "/api/v2/pins/7": () => json({ authToken: "account-token" }),
      "/api/v2/user": () => json({ id: 99, username: "sam" }),
      "/api/v2/resources": () => json(RESOURCES),
      "/identity": () => json({ MediaContainer: { machineIdentifier: "srv-1" } }),
      "/library/sections": () =>
        json({
          MediaContainer: {
            Directory: [
              { key: "1", type: "movie", title: "Films" },
              { key: "2", type: "artist", title: "Music" },
              { key: "3", type: "show", title: "Kids" },
            ],
          },
        }),
    });

    const result = await servers.pollPlexLink(PROFILE);

    expect(result).toEqual({ result: "connected", servers: 1 });
    expect(connections.saveConnection).toHaveBeenCalledWith(
      expect.objectContaining({
        provider: "plex",
        externalKey: "srv-1|99",
        credentials: { token: "server-token" },
        details: expect.objectContaining({
          serverName: "Basement",
          address: LAN,
          userName: "sam",
          importWatchState: true,
          // Listed at sign-in, every one chosen.
          libraries: [
            { id: "1", name: "Films", kind: "movies", selected: true },
            { id: "3", name: "Kids", kind: "shows", selected: true },
          ],
        }),
      })
    );
  });

  it("sends the token only to an address that says it is that server", async () => {
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });
    await servers.startPlexLink(PROFILE);
    fetchMock.mockClear();
    route({
      "/api/v2/pins/7": () => json({ authToken: "account-token" }),
      "/api/v2/user": () => json({ id: 99, username: "sam" }),
      "/api/v2/resources": () => json(RESOURCES),
      "/identity": () => json({}),
    });

    await expect(servers.pollPlexLink(PROFILE)).rejects.toThrow(/None of your Plex servers answered/);
    const probes = fetchMock.mock.calls.flatMap(([url], i) => (String(url).endsWith("/identity") ? [initOf(i).headers] : []));
    expect(probes).toHaveLength(2);
    for (const headers of probes) expect(headers).not.toHaveProperty("X-Plex-Token");
    expect(connections.saveConnection).not.toHaveBeenCalled();
  });

  it("keeps the libraries turned off when the same server is signed in to again", async () => {
    connections.getConnection.mockResolvedValueOnce({
      details: { libraries: [{ id: "3", name: "Kids", kind: "shows", selected: false }] },
    });
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });
    await servers.startPlexLink(PROFILE);
    route({
      "/api/v2/pins/7": () => json({ authToken: "account-token" }),
      "/api/v2/user": () => json({ id: 99, username: "sam" }),
      "/api/v2/resources": () => json(RESOURCES),
      "/identity": () => json({ MediaContainer: { machineIdentifier: "srv-1" } }),
      "/library/sections": () =>
        json({
          MediaContainer: {
            Directory: [
              { key: "1", type: "movie", title: "Films" },
              { key: "3", type: "show", title: "Kids" },
            ],
          },
        }),
    });

    await servers.pollPlexLink(PROFILE);

    expect(connections.getConnection).toHaveBeenCalledWith(PROFILE, "plex", "srv-1|99");
    expect(connections.saveConnection).toHaveBeenCalledWith(
      expect.objectContaining({
        details: expect.objectContaining({
          libraries: [
            { id: "1", name: "Films", kind: "movies", selected: true },
            { id: "3", name: "Kids", kind: "shows", selected: false },
          ],
        }),
      })
    );
  });

  it("uses only a public address for another account's profile", async () => {
    scope.allowPrivateNetwork = false;
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });
    await servers.startPlexLink(PROFILE);
    route({
      "/api/v2/pins/7": () => json({ authToken: "account-token" }),
      "/api/v2/user": () => json({ id: 99, username: "sam" }),
      "/api/v2/resources": () => json(RESOURCES),
      "/identity": () => json({ MediaContainer: { machineIdentifier: "srv-1" } }),
    });

    await servers.pollPlexLink(PROFILE);

    expect(connections.saveConnection).toHaveBeenCalledWith(
      expect.objectContaining({ details: expect.objectContaining({ address: PUBLIC }) })
    );
    // The LAN address was never asked.
    expect(fetchMock.mock.calls.map(([input]) => String(input))).not.toContain(`${LAN}/identity`);
  });

  it("is pending until the code is entered", async () => {
    route({ "/api/v2/pins": () => json({ id: 7, code: "ABCD", expiresIn: 600 }) });
    await servers.startPlexLink(PROFILE);
    route({ "/api/v2/pins/7": () => json({ authToken: null }) });

    expect(await servers.pollPlexLink(PROFILE)).toEqual({ result: "pending", servers: 0 });
  });
});

describe("Jellyfin and Emby sign-in", () => {
  it("checks the server, signs in, and stores the token but never the password", async () => {
    fetchMock
      .mockResolvedValueOnce(json({ ServerName: "Den", Version: "10.10.3", Id: "jf-1", ProductName: "Jellyfin Server" }))
      .mockResolvedValueOnce(json({ AccessToken: "jf-token", ServerId: "jf-1", User: { Id: "u-1", Name: "Sam" } }));

    const details = await servers.signInMediaBrowser(PROFILE, "jellyfin", {
      address: "http://93.184.215.14:8096/",
      username: "sam",
      password: "hunter2",
    });

    expect(details).toMatchObject({ serverName: "Den", address: "http://93.184.215.14:8096", userId: "u-1", userName: "Sam" });
    expect(urlOf(0).pathname).toBe("/System/Info/Public");
    expect(urlOf(1).pathname).toBe("/Users/AuthenticateByName");
    expect(initOf(1).headers).toMatchObject({ Authorization: expect.stringContaining('Client="Fetch"') });
    expect(JSON.parse(initOf(1).body as string)).toEqual({ Username: "sam", Pw: "hunter2" });
    const saved = connections.saveConnection.mock.calls[0]![0] as unknown;
    expect(JSON.stringify(saved)).not.toContain("hunter2");
  });

  it("talks to Emby under /emby with its own header, and refuses a Jellyfin server posing as one", async () => {
    fetchMock.mockResolvedValueOnce(json({ ServerName: "X", Version: "10.10.0", Id: "x", ProductName: "Jellyfin Server" }));

    await expect(
      servers.signInMediaBrowser(PROFILE, "emby", { address: "93.184.215.14:8096", username: "sam", password: "p" })
    ).rejects.toThrow(/Emby/);
    expect(urlOf(0).toString()).toBe("https://93.184.215.14:8096/emby/System/Info/Public");
  });

  it("answers alike for every address that isn't a media server", async () => {
    const outcome = async (answer: () => Promise<Response>) => {
      fetchMock.mockImplementationOnce(answer);
      return servers
        .signInMediaBrowser(PROFILE, "jellyfin", { address: "93.184.215.14:8096", username: "sam", password: "p" })
        .then(() => null, (error: { message: string; kind: string }) => ({ message: error.message, kind: error.kind }));
    };
    const outcomes = [
      await outcome(async () => {
        throw new Error("connect ECONNREFUSED");
      }),
      await outcome(async () => new Response("no", { status: 401 })),
      await outcome(async () => new Response("no", { status: 404 })),
      await outcome(async () => new Response("<html>router</html>")),
      await outcome(async () => json({ anything: "else" })),
    ];
    expect(new Set(outcomes.map((each) => JSON.stringify(each)))).toEqual(
      new Set([JSON.stringify({ message: "No media server answered at that address. Check it and try again.", kind: "unreachable" })])
    );
  });

  it("keeps another account's profile off the home network", async () => {
    scope.allowPrivateNetwork = false;

    await expect(
      servers.signInMediaBrowser(PROFILE, "jellyfin", { address: "http://192.168.1.20:8096", username: "a", password: "b" })
    ).rejects.toMatchObject({ kind: "blocked" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("reports a server blocked at connect time (DNS rebinding) as blocked, not unreachable", async () => {
    const { BlockedAddressError } = await import("./ssrf.js");
    fetchMock.mockRejectedValueOnce(new TypeError("fetch failed", { cause: new BlockedAddressError("jf.example.com") }));

    await expect(
      servers.signInMediaBrowser(PROFILE, "jellyfin", { address: PUBLIC, username: "a", password: "b" })
    ).rejects.toMatchObject({ kind: "blocked" });
  });

  it("reports an answer it can't read in full (such as one past the size limit) as unreachable", async () => {
    const cutOff = new Response(
      new ReadableStream({
        start: (controller) => controller.error(new Error("Response body too large")),
      })
    );
    fetchMock.mockResolvedValueOnce(cutOff);

    await expect(
      servers.signInMediaBrowser(PROFILE, "jellyfin", { address: PUBLIC, username: "a", password: "b" })
    ).rejects.toMatchObject({ kind: "unreachable" });
  });
});

describe("projectServerTitles", () => {
  const at = new Date("2026-02-01T00:00:00Z");

  it("turns played titles into plays, part-watched ones into resume points, and indexes them all", () => {
    const { watches, resume, state } = servers.projectServerTitles(
      {
        movies: [
          { itemId: "m1", imdbId: "tt1", played: true, lastPlayedAt: new Date("2026-01-01T00:00:00Z"), positionSeconds: null, durationSeconds: 6000 },
          { itemId: "m2", imdbId: "tt2", played: false, lastPlayedAt: new Date("2026-01-02T00:00:00Z"), positionSeconds: 1500, durationSeconds: 6000 },
          { itemId: "m3", imdbId: "tt3", played: true, lastPlayedAt: null, positionSeconds: null, durationSeconds: null },
        ],
        episodes: [
          { itemId: "e1", imdbId: "tt9", season: 1, episode: 2, played: true, lastPlayedAt: new Date("2026-01-03T00:00:00Z"), positionSeconds: null, durationSeconds: null },
        ],
      },
      at
    );

    expect(watches).toEqual([
      expect.objectContaining({ type: "movie", imdbId: "tt1", undated: false }),
      // Marked played with no date: dated to the sync, and flagged so a later sync doesn't add it again.
      expect.objectContaining({ type: "movie", imdbId: "tt3", watchedAt: at, undated: true }),
      expect.objectContaining({ type: "episode", seriesImdbId: "tt9", season: 1, episode: 2 }),
    ]);
    expect(resume).toEqual([
      expect.objectContaining({ target: { type: "movie", imdbId: "tt2" }, progress: 25, positionSeconds: 1500 }),
    ]);
    expect(state).toEqual({ movies: { tt1: "m1", tt2: "m2", tt3: "m3" }, episodes: { "tt9:1:2": "e1" } });
  });
});

describe("syncing a Jellyfin server", () => {
  const VIEWS = [
    { Id: "v-films", Name: "Films", CollectionType: "movies" },
    { Id: "v-tv", Name: "TV", CollectionType: "tvshows" },
    { Id: "v-music", Name: "Music", CollectionType: "music" },
    { Id: "v-kids", Name: "Kids" },
  ];
  const connection = {
    id: "c1",
    profileId: PROFILE,
    provider: "jellyfin",
    externalKey: "jf-1|u-1",
    credentials: { token: "jf-token" },
    details: { serverName: "Den", address: PUBLIC, serverId: "jf-1", userId: "u-1", userName: "Sam", importWatchState: true },
    state: {},
    createdAt: new Date(),
    updatedAt: new Date(),
  };

  it("reads movies, series and episodes, imports them and keeps the index", async () => {
    fetchMock.mockImplementation(async (input: string) => {
      if (new URL(input).pathname === "/UserViews") return json({ Items: VIEWS });
      const type = new URL(input).searchParams.get("includeItemTypes");
      if (type === "Movie") {
        return json({ Items: [{ Id: "m1", Name: "Heat", ProviderIds: { Imdb: "tt0113277" }, UserData: { Played: true, LastPlayedDate: "2026-01-01T00:00:00Z" } }], TotalRecordCount: 1 });
      }
      if (type === "Series") return json({ Items: [{ Id: "s1", ProviderIds: { Imdb: "tt5753856" } }], TotalRecordCount: 1 });
      return json({
        Items: [{ Id: "e1", SeriesId: "s1", ParentIndexNumber: 1, IndexNumber: 1, UserData: { Played: true, LastPlayedDate: "2026-01-02T00:00:00Z" } }],
        TotalRecordCount: 1,
      });
    });

    const summary = await sync(connection);

    expect(summary).toEqual({ movies: 1, episodes: 1, resumePoints: 1, skipped: 0 });
    expect(urlOf(0).pathname).toBe("/UserViews");
    expect(urlOf(1).searchParams.get("userId")).toBe("u-1");
    // Every library chosen (the default): the whole server, no parentId.
    expect(urlOf(1).searchParams.has("parentId")).toBe(false);
    expect(storedDetails.get("c1")).toEqual(
      expect.objectContaining({
        libraries: [
          { id: "v-films", name: "Films", kind: "movies", selected: true },
          { id: "v-tv", name: "TV", kind: "shows", selected: true },
          { id: "v-kids", name: "Kids", kind: "mixed", selected: true },
        ],
      })
    );
    expect(connections.updateConnectionState).toHaveBeenCalledWith("c1", {
      movies: { tt0113277: "m1" },
      episodes: { "tt5753856:1:1": "e1" },
    });
  });

  it("reads only the chosen libraries, by parentId, and indexes only them", async () => {
    fetchMock.mockImplementation(async (input: string) => {
      const url = new URL(input);
      if (url.pathname === "/UserViews") return json({ Items: VIEWS });
      const parent = url.searchParams.get("parentId");
      const type = url.searchParams.get("includeItemTypes");
      if (type === "Movie" && parent === "v-films") {
        return json({ Items: [{ Id: "m1", ProviderIds: { Imdb: "tt1" }, UserData: { Played: true, LastPlayedDate: "2026-01-01T00:00:00Z" } }], TotalRecordCount: 1 });
      }
      if (type === "Movie" && parent === "v-kids") {
        return json({ Items: [{ Id: "m2", ProviderIds: { Imdb: "tt2" }, UserData: { Played: true, LastPlayedDate: "2026-01-01T00:00:00Z" } }], TotalRecordCount: 1 });
      }
      return json({ Items: [], TotalRecordCount: 0 });
    });
    const chosen = {
      ...connection,
      details: {
        ...connection.details,
        libraries: [
          { id: "v-films", name: "Films", kind: "movies", selected: true },
          { id: "v-kids", name: "Kids", kind: "mixed", selected: false },
        ],
      },
    };

    await sync(chosen);

    const parents = fetchMock.mock.calls
      .map(([input]) => new URL(input as string))
      .filter((url) => url.pathname === "/Items")
      .map((url) => url.searchParams.get("parentId"));
    // Films was chosen, Kids wasn't, and TV is new on the server so it's read.
    expect(new Set(parents)).toEqual(new Set(["v-films", "v-tv"]));
    expect(connections.updateConnectionState).toHaveBeenCalledWith("c1", { movies: { tt1: "m1" }, episodes: {} });
    expect(storedDetails.get("c1")).toEqual(
      expect.objectContaining({
        libraries: [
          { id: "v-films", name: "Films", kind: "movies", selected: true },
          { id: "v-tv", name: "TV", kind: "shows", selected: true },
          { id: "v-kids", name: "Kids", kind: "mixed", selected: false },
        ],
      })
    );
  });

  it("after the first pass, only imports what the server dated since the last one", async () => {
    fetchMock.mockImplementation(async (input: string) => {
      if (new URL(input).pathname === "/UserViews") return json({ Items: VIEWS });
      const type = new URL(input).searchParams.get("includeItemTypes");
      if (type !== "Movie") return json({ Items: [], TotalRecordCount: 0 });
      return json({
        Items: [
          { Id: "old", ProviderIds: { Imdb: "tt1" }, UserData: { Played: true, LastPlayedDate: "2025-06-01T00:00:00Z" } },
          { Id: "new", ProviderIds: { Imdb: "tt2" }, UserData: { Played: true, LastPlayedDate: "2026-01-10T00:00:00Z" } },
          { Id: "undated", ProviderIds: { Imdb: "tt3" }, UserData: { Played: true } },
        ],
        TotalRecordCount: 3,
      });
    });

    await sync({ ...connection, details: { ...connection.details, lastSyncedAt: "2026-01-05T00:00:00Z" } });

    const [, watches] = importTrackerItems.mock.calls[0] as unknown as [string, { imdbId: string }[]];
    expect(watches.map((watch) => watch.imdbId)).toEqual(["tt2"]);
    // The index still covers everything, for marking plays.
    expect(connections.updateConnectionState).toHaveBeenCalledWith("c1", {
      movies: { tt1: "old", tt2: "new", tt3: "undated" },
      episodes: {},
    });
  });

  it("keeps a choice made in Settings while the server was being read", async () => {
    fetchMock.mockImplementation(async (input: string) => {
      if (new URL(input).pathname === "/UserViews") return json({ Items: VIEWS });
      // Settings changes the connection mid-sync.
      storedDetails.set("c1", {
        ...storedDetails.get("c1"),
        importWatchState: false,
        libraries: [{ id: "v-tv", name: "TV", kind: "shows", selected: false }],
      });
      return json({ Items: [], TotalRecordCount: 0 });
    });

    await sync(connection);

    expect(storedDetails.get("c1")).toEqual(
      expect.objectContaining({
        importWatchState: false,
        libraries: expect.arrayContaining([{ id: "v-tv", name: "TV", kind: "shows", selected: false }]),
        lastSyncedAt: expect.any(String),
      })
    );
  });

  it("still reads the server when its libraries can't be listed, keeping the stored list", async () => {
    const stored = [{ id: "v-films", name: "Films", kind: "movies", selected: true }];
    fetchMock.mockImplementation(async (input: string) => {
      if (new URL(input).pathname === "/UserViews") return new Response("", { status: 500 });
      return json({ Items: [], TotalRecordCount: 0 });
    });

    await sync({ ...connection, details: { ...connection.details, libraries: stored } });

    const items = fetchMock.mock.calls.map(([input]) => new URL(input as string)).filter((url) => url.pathname === "/Items");
    expect(items.length).toBeGreaterThan(0);
    expect(storedDetails.get("c1")).toEqual(expect.objectContaining({ libraries: stored, lastSyncedAt: expect.any(String) }));
    expect(logger.warn).toHaveBeenCalled();
  });

  describe("a library the last sync didn't read", () => {
    const OLD_PLAY = {
      Items: [{ Id: "old", ProviderIds: { Imdb: "tt1" }, UserData: { Played: true, LastPlayedDate: "2025-06-01T00:00:00Z" } }],
      TotalRecordCount: 1,
    };
    const views = [
      { Id: "v-films", Name: "Films", CollectionType: "movies" },
      { Id: "v-tv", Name: "TV", CollectionType: "tvshows" },
    ];
    const libraries = (tvSelected: boolean) => [
      { id: "v-films", name: "Films", kind: "movies", selected: true },
      { id: "v-tv", name: "TV", kind: "shows", selected: tvSelected },
    ];
    const serve = () =>
      fetchMock.mockImplementation(async (input: string) => {
        const url = new URL(input);
        if (url.pathname === "/UserViews") return json({ Items: views });
        return url.searchParams.get("includeItemTypes") === "Movie" ? json(OLD_PLAY) : json({ Items: [], TotalRecordCount: 0 });
      });
    const watchedIds = () =>
      ((importTrackerItems.mock.calls[0] as unknown as [string, { imdbId: string }[]])[1] ?? []).map((watch) => watch.imdbId);

    it("is read in full once chosen, older plays included", async () => {
      serve();
      await sync({
        ...connection,
        details: { ...connection.details, lastSyncedAt: "2026-01-05T00:00:00Z", libraries: libraries(true), coveredLibraries: ["v-films"] },
      });

      expect(watchedIds()).toEqual(["tt1"]);
      expect(storedDetails.get("c1")).toEqual(expect.objectContaining({ coveredLibraries: ["v-films", "v-tv"] }));
    });

    it("isn't, when the libraries read are the same as last time", async () => {
      serve();
      await sync({
        ...connection,
        details: { ...connection.details, lastSyncedAt: "2026-01-05T00:00:00Z", libraries: libraries(true), coveredLibraries: ["v-films", "v-tv"] },
      });

      expect(watchedIds()).toEqual([]);
    });
  });

  it("only indexes when importing watch progress is off", async () => {
    fetchMock.mockImplementation(async () => json({ Items: [], TotalRecordCount: 0 }));

    await sync({ ...connection, details: { ...connection.details, importWatchState: false } });

    expect(importTrackerItems).not.toHaveBeenCalled();
    expect(connections.updateConnectionState).toHaveBeenCalled();
  });
});

describe("syncing a Plex server", () => {
  it("skips the sections that weren't chosen", async () => {
    fetchMock.mockImplementation(async (input: string) => {
      const url = new URL(input);
      if (url.pathname === "/library/sections") {
        return json({
          MediaContainer: {
            Directory: [
              { key: "1", type: "movie", title: "Films" },
              { key: "3", type: "show", title: "Kids" },
              { key: "4", type: "show", title: "TV" },
            ],
          },
        });
      }
      if (url.pathname === "/library/sections/1/all") {
        return json({ MediaContainer: { Metadata: [{ ratingKey: "42", Guid: [{ id: "imdb://tt1" }], viewCount: 1, lastViewedAt: 1767225600 }] } });
      }
      if (url.pathname === "/library/sections/4/all" && url.searchParams.get("type") === "2") {
        return json({ MediaContainer: { Metadata: [{ ratingKey: "s9", Guid: [{ id: "imdb://tt9" }] }] } });
      }
      if (url.pathname === "/library/sections/4/all" && url.searchParams.get("type") === "4") {
        return json({ MediaContainer: { Metadata: [{ ratingKey: "e7", grandparentRatingKey: "s9", parentIndex: 1, index: 2 }] } });
      }
      throw new Error(`unexpected ${url}`);
    });
    const connection = {
      id: "p1",
      profileId: PROFILE,
      provider: "plex",
      credentials: { token: "t" },
      details: {
        serverName: "Basement",
        address: PUBLIC,
        serverId: "srv-1",
        userId: "99",
        userName: "sam",
        importWatchState: true,
        libraries: [
          { id: "1", name: "Films", kind: "movies", selected: true },
          { id: "3", name: "Kids", kind: "shows", selected: false },
          { id: "4", name: "TV", kind: "shows", selected: true },
        ],
      },
      state: {},
    };

    await sync(connection);

    expect(fetchMock.mock.calls.map(([input]) => new URL(input as string).pathname)).not.toContain("/library/sections/3/all");
    expect(connections.updateConnectionState).toHaveBeenCalledWith("p1", { movies: { tt1: "42" }, episodes: { "tt9:1:2": "e7" } });
  });
});

describe("mergeLibraries", () => {
  it("keeps the choices for libraries seen before, starts new ones on, and drops gone ones", () => {
    expect(
      servers.mergeLibraries(
        [
          { id: "a", name: "A", kind: "movies", selected: false },
          { id: "gone", name: "Gone", kind: "shows", selected: false },
        ],
        [
          { id: "a", name: "A renamed", kind: "movies" },
          { id: "b", name: "B", kind: "shows" },
        ]
      )
    ).toEqual([
      { id: "a", name: "A renamed", kind: "movies", selected: false },
      { id: "b", name: "B", kind: "shows", selected: true },
    ]);
  });
});

describe("marking plays on the servers", () => {
  it("marks a movie played on each server that has it, by the index", async () => {
    connections.listProfileConnections.mockImplementation(async (_profileId: string, provider: string) =>
      provider === "plex"
        ? [
            {
              id: "p1",
              profileId: PROFILE,
              provider: "plex",
              credentials: { token: "t" },
              details: { address: PUBLIC, userId: "99" },
              state: { movies: { tt1: "4242" } },
            },
          ]
        : []
    );
    fetchMock.mockResolvedValue(json({}));

    await servers.pushPlayedToMediaServers(PROFILE, { type: "movie", imdbId: "tt1" }, logger);
    await servers.pushPlayedToMediaServers(PROFILE, { type: "movie", imdbId: "tt-unknown" }, logger);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(urlOf(0).pathname).toBe("/:/scrobble");
    expect(urlOf(0).searchParams.get("key")).toBe("4242");
  });
});

describe("what a sync may read", () => {
  const server = (id: string) => ({
    id,
    provider: "jellyfin",
    profileId: "p1",
    credentials: { token: "t" },
    details: { address: PUBLIC, userId: "u1", userName: "Ada", importWatchState: true },
  });

  it("takes no more of a page than it asked for, and nothing of the wrong type or size", async () => {
    const film = (n: number) => ({ Id: `m${n}`, Name: "x".repeat(1_000), ProviderIds: { Imdb: `tt${n}` }, UserData: { Played: true, PlayCount: "9" } });
    fetchMock.mockImplementation(async (input: string) => {
      const url = new URL(String(input));
      if (url.pathname.endsWith("/UserViews")) return Response.json({ Items: [] });
      const films = url.searchParams.get("includeItemTypes") === "Movie" && url.searchParams.get("startIndex") === "0";
      const Items = films ? [{ ...film(0), Id: "x".repeat(501) }, ...Array.from({ length: 2_000 }, (_, i) => film(i + 1))] : [];
      return Response.json({ Items, TotalRecordCount: Items.length ? 500 : 0 });
    });
    await sync(server("limits"));
    const [, watches] = importTrackerItems.mock.calls[0] as unknown as [string, { title?: string }[]];
    expect(watches).toHaveLength(499);
    expect(watches[0]!.title).toBeUndefined();
  });

  it("shares one sync between those who ask for it at once", async () => {
    fetchMock.mockImplementation(async () => Response.json({ Items: [] }));
    const connection = server("shared") as never;
    storedDetails.set("shared", {});
    const first = servers.syncMediaServer(connection, logger);
    expect(servers.syncMediaServer(connection, logger)).toBe(first);
    await first;
    const again = servers.syncMediaServer(connection, logger);
    expect(again).not.toBe(first);
    await again;
  });

  it("ends when its items, bytes or time are used up", () => {
    const budget = new servers.SyncBudget({ items: 3, bytes: 10 });
    expect(budget.takePage([1, 2])).toEqual([1, 2]);
    expect(budget.itemsSpent).toBe(false);
    expect(budget.takePage([3, 4])).toEqual([3]);
    expect(budget.itemsSpent).toBe(true);
    budget.countBytes(10);
    expect(() => budget.countBytes(1)).toThrow("too large");
    expect(() => new servers.SyncBudget({ timeoutMs: -1 }).checkTime()).toThrow("too long");
  });
});
