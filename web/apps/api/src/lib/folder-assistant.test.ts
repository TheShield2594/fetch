import { beforeEach, describe, expect, it, vi } from "vitest";

const callAiProvider = vi.fn();
const getAiConfig = vi.fn();
const accountOwnerForProfile = vi.fn();
const searchEntities = vi.fn();
const regionWatchProviders = vi.fn();
const buildTasteProfile = vi.fn();
const isKidsProfile = vi.fn();
const refuseKidsProfile = vi.fn();
let tmdbConfigured = true;
let region = "US";
let services: string[] = [];

vi.mock("./ai.js", () => ({
  callAiProvider: (...a: unknown[]) => callAiProvider(...a),
  getAiConfig: (...a: unknown[]) => getAiConfig(...a),
  buildTasteProfile: (...a: unknown[]) => buildTasteProfile(...a),
  isKidsProfile: (...a: unknown[]) => isKidsProfile(...a),
  refuseKidsProfile: (...a: unknown[]) => refuseKidsProfile(...a),
}));
vi.mock("./integration-owner.js", () => ({
  accountOwnerForProfile: (...a: unknown[]) => accountOwnerForProfile(...a),
  outboundScopeForOwner: async () => ({ allowPrivate: false }),
}));
vi.mock("./settings.js", () => ({
  getRegionSetting: async () => region,
  getStreamingProvidersSetting: async () => services,
}));
vi.mock("./tmdb-client.js", () => ({
  getTmdb: async () => {
    if (!tmdbConfigured) {
      const { TmdbNotConfiguredError } = await import("./tmdb-errors.js");
      throw new TmdbNotConfiguredError();
    }
    return {
      searchEntities: (...a: unknown[]) => searchEntities(...a),
      regionWatchProviders: (...a: unknown[]) => regionWatchProviders(...a),
      getLanguage: () => "en-US",
    };
  },
}));
vi.mock("./prisma.js", () => ({ prisma: {} }));

const { regionWatchProvidersCache } = await import("./cache.js");
const { AiNotConfiguredError, AiAnswerError } = await import("./ai-assistant.js");
const {
  buildFolderPrompt,
  matchNetwork,
  matchStreamingService,
  readFolderAnswer,
  readFolderEdits,
  resolveFolder,
  suggestHomeFolders,
  MAX_SUGGESTED_FOLDERS,
} = await import("./folder-assistant.js");
const { validateCollections } = await import("./collections.js");

const PROVIDERS = [
  { id: 8, name: "Netflix", logo: null },
  { id: 1796, name: "Netflix basic with Ads", logo: null },
  { id: 9, name: "Amazon Prime Video", logo: null },
  { id: 1899, name: "Max", logo: null },
  { id: 350, name: "Apple TV+", logo: null },
  { id: 337, name: "Disney Plus", logo: null },
];

const ROWS = [
  {
    id: "genres",
    title: "Genres",
    folders: [
      { id: "fa", title: "Action", sources: ["TMDB movies: Action"] },
      { id: "fc", title: "Comedy" },
      { id: "fc2", title: "Comedies" },
    ],
  },
];

const answer = (value: unknown) => callAiProvider.mockResolvedValue(JSON.stringify(value));

beforeEach(() => {
  vi.clearAllMocks();
  regionWatchProvidersCache.clear();
  tmdbConfigured = true;
  region = "US";
  services = [];
  accountOwnerForProfile.mockResolvedValue("owner-1");
  getAiConfig.mockResolvedValue({ url: "https://ai.example/v1", headers: {}, payload: { model: "m" } });
  regionWatchProviders.mockResolvedValue(PROVIDERS);
  isKidsProfile.mockResolvedValue(false);
  buildTasteProfile.mockResolvedValue({ topGenres: [], topRated: [], recentTitles: [], watchedImdbIds: new Set(), avgRating: null });
});

describe("buildFolderPrompt", () => {
  it("tells the model the rows there are, the region, the user's services and the request", () => {
    const prompt = buildFolderPrompt(ROWS, "streaming row", { region: "GB", services: ["Netflix", "Max"] });
    expect(prompt).toContain('"id": "genres"');
    expect(prompt).toContain('"title": "Comedy"');
    expect(prompt).toContain('"id": "fa"');
    expect(prompt).toContain("TMDB movies: Action");
    expect(prompt).toContain("region is GB");
    expect(prompt).toContain("streaming services they use: Netflix, Max");
    expect(prompt).toContain("streaming row");
  });

  it("tells the model what they watch and rate, or that there is nothing yet", () => {
    const taste = { topGenres: ["Horror", "Thriller"], topRated: ["Hereditary (9/10)"], recentTitles: ["Talk to Me"] };
    const prompt = buildFolderPrompt([], "more like what I watch", { region: "US", services: [], taste });
    expect(prompt).toContain("Top genres: Horror, Thriller");
    expect(prompt).toContain("Rated highly: Hereditary (9/10)");
    expect(prompt).toContain("Watched lately: Talk to Me");
    expect(buildFolderPrompt([], "x", { region: "US", services: [], taste: null })).toContain("There's no watch history or ratings yet.");
  });

  it("asks for something useful when nothing was typed", () => {
    expect(buildFolderPrompt([], "  ", { region: "US", services: [] })).toContain("Suggest one or two useful folder rows");
  });
});

describe("matchStreamingService", () => {
  it("finds a service by its name, a name people use for it, or the start of its name", () => {
    expect(matchStreamingService("netflix", PROVIDERS)?.id).toBe(8);
    expect(matchStreamingService("HBO Max", PROVIDERS)?.id).toBe(1899);
    expect(matchStreamingService("Prime Video", PROVIDERS)?.id).toBe(9);
    expect(matchStreamingService("Apple TV Plus", PROVIDERS)?.id).toBe(350);
    expect(matchStreamingService("Disney+", PROVIDERS)?.id).toBe(337);
    expect(matchStreamingService("Amazon", PROVIDERS)?.id).toBe(9);
    expect(matchStreamingService("Crunchyroll", PROVIDERS)).toBeNull();
  });
});

describe("matchNetwork", () => {
  it("finds a network by its name or another name for it, and nothing it doesn't know", () => {
    expect(matchNetwork("hbo")?.id).toBe(49);
    expect(matchNetwork("BBC")?.id).toBe(4);
    expect(matchNetwork("Apple TV+")?.id).toBe(2552);
    expect(matchNetwork("Channel 5")).toBeNull();
  });
});

describe("readFolderEdits", () => {
  it("keeps renames, merges and removals of folders the page has, each folder changed once", () => {
    const { edits, dropped } = readFolderEdits(ROWS, {
      edits: [
        { op: "renameRow", rowId: "genres", title: " By genre " },
        { op: "mergeFolders", rowId: "genres", into: "fc", from: ["fc2", "fc"] },
        { op: "renameFolder", rowId: "genres", folderId: "fa", title: "Action & Adventure" },
        // Already merged; not in the row; an op it doesn't know; a row the page doesn't have.
        { op: "removeFolder", rowId: "genres", folderId: "fc2" },
        { op: "removeFolder", rowId: "genres", folderId: "nope" },
        { op: "delete", rowId: "genres", folderId: "fa" },
        { op: "renameRow", rowId: "other", title: "x" },
      ],
    });
    expect(edits).toEqual([
      { op: "renameRow", rowId: "genres", title: "By genre" },
      { op: "mergeFolders", rowId: "genres", into: "fc", from: ["fc2"] },
      { op: "renameFolder", rowId: "genres", folderId: "fa", title: "Action & Adventure" },
    ]);
    expect(dropped).toBe(4);
  });

  it("reads an answer with edits and no rows", () => {
    expect(readFolderAnswer(ROWS, { edits: [] }).drafts).toEqual([]);
    expect(readFolderEdits(ROWS, { rows: [] })).toEqual({ edits: [], dropped: 0 });
  });
});

describe("readFolderAnswer", () => {
  it("adds to a row the page has by its id, and makes the others new", () => {
    const { drafts } = readFolderAnswer(ROWS, {
      summary: "ok",
      rows: [
        { id: "genres", title: "ignored", folders: [{ title: "Horror", genres: ["Horror"], media: "movie" }, { title: "comedy" }] },
        { title: "Streaming", tileShape: "landscape", folders: [{ title: "Netflix", emoji: "🍿", streaming: ["Netflix"] }] },
      ],
    });
    expect(drafts.map((d) => [d.rowId, d.title, d.tileShape])).toEqual([
      ["genres", "Genres", "POSTER"],
      [null, "Streaming", "LANDSCAPE"],
    ]);
    // A folder the row already has isn't made again.
    expect(drafts[0]!.folders.map((f) => f.title)).toEqual(["Horror"]);
    expect(drafts[0]!.folders[0]!.media).toEqual(["MOVIE"]);
    // No media named means films and shows.
    expect(drafts[1]!.folders[0]).toMatchObject({ emoji: "🍿", media: ["MOVIE", "TV"], streaming: ["Netflix"] });
  });

  it("treats an unknown id as a new row, and keeps to the limits", () => {
    const rows = Array.from({ length: 5 }, (_, n) => ({
      id: `x${n}`,
      title: `Row ${n}`,
      folders: Array.from({ length: 10 }, (_, m) => ({ title: `F${n}-${m}`, genres: ["Drama"] })),
    }));
    const { drafts, cut } = readFolderAnswer(ROWS, { rows });
    expect(drafts).toHaveLength(3);
    expect(drafts.every((d) => d.rowId === null)).toBe(true);
    expect(drafts.flatMap((d) => d.folders)).toHaveLength(MAX_SUGGESTED_FOLDERS);
    expect(cut).toBe(20);
  });

  it("refuses an answer with no rows, and keeps no emoji that is really text", () => {
    expect(() => readFolderAnswer(ROWS, { summary: "x" })).toThrow(AiAnswerError);
    const { drafts } = readFolderAnswer([], { rows: [{ title: "R", folders: [{ title: "A", emoji: "<b>hi</b>", genres: ["Action"] }] }] });
    expect(drafts[0]!.folders[0]!.emoji).toBeNull();
  });
});

describe("resolveFolder", () => {
  const draft = (over: Record<string, unknown> = {}) => ({
    title: "Netflix",
    emoji: null,
    media: ["MOVIE", "TV"] as ("MOVIE" | "TV")[],
    streaming: [] as string[],
    studios: [] as string[],
    networks: [] as string[],
    genres: [] as string[],
    withoutGenres: [] as string[],
    yearFrom: null,
    yearTo: null,
    keywords: [] as string[],
    minRating: null,
    language: null,
    sort: "popular" as const,
    ...over,
  });

  it("makes one Discover source a media type for a streaming service, in the user's region", async () => {
    const folder = await resolveFolder(draft({ streaming: ["Netflix"] }), "LANDSCAPE", PROVIDERS, "GB", null, new Map());
    expect(folder).toMatchObject({
      title: "Netflix",
      tileShape: "LANDSCAPE",
      sources: [
        { provider: "tmdb", tmdbSourceType: "DISCOVER", title: "Films", mediaType: "MOVIE", sortBy: "popularity.desc", filters: { watchRegion: "GB", withWatchProviders: "8" } },
        { title: "Shows", mediaType: "TV", filters: { watchRegion: "GB", withWatchProviders: "8" } },
      ],
    });
    expect((folder as { description: string }).description).toBe("Films on Netflix · most popular first; Shows on Netflix · most popular first");
  });

  it("keeps the media type TMDB can fill, and refuses a folder none can", async () => {
    const horror = await resolveFolder(draft({ title: "Horror", genres: ["Horror"] }), "POSTER", [], "US", null, new Map());
    expect(typeof horror).not.toBe("string");
    expect((horror as { sources: { mediaType: string; title: string }[] }).sources).toEqual([
      expect.objectContaining({ mediaType: "MOVIE", title: "Horror", filters: { withGenres: "27" } }),
    ]);
    const nothing = await resolveFolder(draft({ title: "Everything" }), "POSTER", [], "US", null, new Map());
    expect(nothing).toMatch(/needs at least one filter/);
    const unknown = await resolveFolder(draft({ streaming: ["Crunchyroll"] }), "POSTER", PROVIDERS, "US", null, new Map());
    expect(unknown).toBe("Couldn't make “Netflix”: TMDB lists no “Crunchyroll” service in US.");
  });

  it("finds studios on TMDB and names them, for films and shows alike", async () => {
    searchEntities.mockResolvedValue([{ id: 99999, name: "A24 Films LLC" }, { id: 41077, name: "A24" }]);
    const folder = await resolveFolder(draft({ title: "A24", studios: ["a24"] }), "POSTER", [], "US", { searchEntities }, new Map(), new Map());
    expect(searchEntities).toHaveBeenCalledWith("company", "a24");
    const sources = (folder as { sources: { mediaType: string; filters: Record<string, unknown> }[] }).sources;
    expect(sources.map((s) => [s.mediaType, s.filters.withCompanies])).toEqual([["MOVIE", "41077"], ["TV", "41077"]]);
    expect((folder as { description: string }).description).toContain("Films by A24");
    // Without a key, a studio can't be looked up.
    expect(await resolveFolder(draft({ studios: ["A24"] }), "POSTER", [], "US", null, new Map())).toBe("Couldn't make “Netflix”: studios need a TMDB key.");
  });

  it("makes a network folder of shows, and refuses a network it doesn't know or one asked for films", async () => {
    const hbo = await resolveFolder(draft({ title: "HBO", networks: ["HBO"] }), "LANDSCAPE", [], "US", null, new Map());
    expect((hbo as { sources: unknown[] }).sources).toEqual([
      expect.objectContaining({ title: "HBO", mediaType: "TV", filters: { withNetworks: "49" } }),
    ]);
    expect((hbo as { description: string }).description).toBe("Shows from HBO · most popular first");
    expect(await resolveFolder(draft({ networks: ["HBO"], media: ["MOVIE"] }), "POSTER", [], "US", null, new Map())).toMatch(/only have shows/);
    expect(await resolveFolder(draft({ networks: ["Channel 5"] }), "POSTER", [], "US", null, new Map())).toMatch(/isn't a TV network the assistant knows/);
  });

  it("keeps announced titles out of a newest-first folder", async () => {
    const folder = await resolveFolder(draft({ genres: ["Comedy"], media: ["MOVIE"], sort: "newest" }), "POSTER", [], "US", null, new Map());
    expect((folder as { sources: { sortBy: string; filters: Record<string, unknown> }[] }).sources[0]).toMatchObject({
      sortBy: "primary_release_date.desc",
      filters: { withGenres: "35", voteCountGte: 10 },
    });
  });

  it("looks each keyword up once for all the folders", async () => {
    searchEntities.mockResolvedValue([{ id: 4565, name: "dystopia" }]);
    const cache = new Map();
    const tmdb = { searchEntities };
    await resolveFolder(draft({ keywords: ["dystopia"] }), "POSTER", [], "US", tmdb, cache);
    await resolveFolder(draft({ title: "Other", keywords: ["Dystopia"] }), "POSTER", [], "US", tmdb, cache);
    expect(searchEntities).toHaveBeenCalledTimes(1);
  });
});

describe("suggestHomeFolders", () => {
  it("makes rows the TV can save, adds to rows the page has, and saves nothing", async () => {
    services = ["netflix", "max"];
    answer({
      summary: "Made a streaming row and added Horror.",
      rows: [
        { title: "Streaming", tileShape: "landscape", folders: [{ title: "Netflix", streaming: ["Netflix"] }, { title: "Max", streaming: ["HBO Max"] }] },
        { id: "genres", folders: [{ title: "Horror", genres: ["Horror"], media: "movie" }] },
      ],
    });
    const result = await suggestHomeFolders("p1", ROWS, "my services, and horror");
    const [, , prompt] = callAiProvider.mock.calls[0]!;
    expect(prompt).toContain("streaming services they use: Netflix, Max");
    expect(result.summary).toBe("Made a streaming row and added Horror.");
    expect(result.rows).toHaveLength(1);
    expect(result.rows[0]!.folders.map((f) => f.sources[0]!.filters.withWatchProviders)).toEqual(["8", "1899"]);
    expect(result.additions).toEqual([{ rowId: "genres", folders: [expect.objectContaining({ title: "Horror" })] }]);
    expect(result.edits).toEqual([]);
    expect(buildTasteProfile).toHaveBeenCalledWith("p1");
    // What the page will save passes the collections document's own checks.
    expect(validateCollections([...result.rows, { id: "genres", title: "Genres", folders: result.additions[0]!.folders }]).ok).toBe(true);
  });

  it("names the folders it couldn't make, and works without a TMDB key for genres and known services", async () => {
    tmdbConfigured = false;
    answer({
      rows: [{ title: "Mix", folders: [{ title: "Netflix", streaming: ["Netflix"] }, { title: "Cyberpunk", keywords: ["cyberpunk"] }] }],
    });
    const result = await suggestHomeFolders("p1", [], "");
    expect(result.rows[0]!.folders.map((f) => f.title)).toEqual(["Netflix"]);
    expect(result.summary).toContain("Couldn't make “Cyberpunk”: keywords need a TMDB key.");
    expect(regionWatchProviders).not.toHaveBeenCalled();
  });

  it("returns tidy-ups alone, and works when the taste profile can't be read", async () => {
    buildTasteProfile.mockRejectedValue(new Error("db down"));
    answer({ summary: "Merged the duplicates.", edits: [{ op: "mergeFolders", rowId: "genres", into: "fc", from: ["fc2"] }, { op: "removeFolder", rowId: "genres", folderId: "x" }] });
    const result = await suggestHomeFolders("p1", ROWS, "tidy my folders");
    expect(result.edits).toEqual([{ op: "mergeFolders", rowId: "genres", into: "fc", from: ["fc2"] }]);
    expect(result.summary).toBe("Merged the duplicates. One change to your folders didn't match them and was left out.");
    expect(callAiProvider.mock.calls[0]![2]).toContain("There's no watch history or ratings yet.");
  });

  it.each([
    ["is a kids profile", () => isKidsProfile.mockResolvedValue(true)],
    ["can't be checked", () => isKidsProfile.mockRejectedValue(new Error("db down"))],
  ])("sends no watch history when the profile %s", async (_name, arrange) => {
    arrange();
    buildTasteProfile.mockResolvedValue({ topGenres: ["Animation"], topRated: ["Bluey (10/10)"], recentTitles: ["Bluey"], watchedImdbIds: new Set(), avgRating: 10 });
    answer({ summary: "Done.", rows: [] });
    await suggestHomeFolders("p1", ROWS, "more like what I watch");
    expect(callAiProvider.mock.calls[0]![2]).not.toContain("Bluey");
    expect(buildTasteProfile).not.toHaveBeenCalled();
  });

  it("asks about the profile again as it sends watch history, and only then", async () => {
    answer({ summary: "Done.", rows: [] });
    await suggestHomeFolders("p1", ROWS, "more like what I watch");
    await callAiProvider.mock.calls[0]![4]();
    expect(refuseKidsProfile).toHaveBeenCalledWith("p1");

    isKidsProfile.mockResolvedValue(true);
    await suggestHomeFolders("p1", ROWS, "scary films");
    expect(callAiProvider.mock.calls[1]![4]).toBeUndefined();
  });

  it("says so when nothing could be made, and needs the account's provider", async () => {
    answer({ summary: "Here you go.", rows: [] });
    expect((await suggestHomeFolders("p1", [], "x")).summary).toBe("Here you go. Nothing was made.");
    getAiConfig.mockResolvedValue(null);
    await expect(suggestHomeFolders("p1", [], "x")).rejects.toBeInstanceOf(AiNotConfiguredError);
  });
});
