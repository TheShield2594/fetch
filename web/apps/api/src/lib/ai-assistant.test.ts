import { beforeEach, describe, expect, it, vi } from "vitest";
import type { HomeRow } from "./home-layout.js";

const callAiProvider = vi.fn();
const getAiConfig = vi.fn();
const accountOwnerForProfile = vi.fn();
const search = vi.fn();

vi.mock("./ai.js", () => ({
  callAiProvider: (...a: unknown[]) => callAiProvider(...a),
  getAiConfig: (...a: unknown[]) => getAiConfig(...a),
}));
vi.mock("./integration-owner.js", () => ({
  accountOwnerForProfile: (...a: unknown[]) => accountOwnerForProfile(...a),
  outboundScopeForOwner: async () => ({ allowPrivate: false }),
}));
const searchEntities = vi.fn();
let tmdbConfigured = true;
vi.mock("./tmdb-client.js", () => ({
  getTmdb: async () => {
    if (!tmdbConfigured) {
      const { TmdbNotConfiguredError } = await import("./tmdb-errors.js");
      throw new TmdbNotConfiguredError();
    }
    return { searchArtwork: (...a: unknown[]) => search(...a), searchEntities: (...a: unknown[]) => searchEntities(...a) };
  },
}));
const listCreate = vi.fn();
const transaction = vi.fn();
const kvDeleteMany = vi.fn();
vi.mock("./prisma.js", () => ({
  prisma: {
    list: { create: (...a: unknown[]) => listCreate(...a) },
    kV: { deleteMany: (...a: unknown[]) => kvDeleteMany(...a) },
    $transaction: (...a: unknown[]) => transaction(...a),
  },
}));
const resolveSmartList = vi.fn();
vi.mock("./smart-lists.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./smart-lists.js")>()),
  resolveSmartList: (...a: unknown[]) => resolveSmartList(...a),
}));

const {
  AiAnswerError,
  AiNotConfiguredError,
  ArtworkLookupError,
  NewRowError,
  applyDraft,
  applyLayoutAnswer,
  buildLayoutPrompt,
  checkProposedRules,
  createProposedRows,
  extractJson,
  readProposedRows,
  readPinsAnswer,
  resolveProposedRow,
  readCoverAnswer,
  suggestFolderCovers,
  suggestHomeLayout,
  suggestTvSettings,
  buildTvSettingsPrompt,
} = await import("./ai-assistant.js");

const row = (key: string, over: Partial<HomeRow> = {}): HomeRow => ({
  key,
  title: key,
  defaultTitle: key,
  hidden: false,
  source: "addon",
  addonName: "Cinemeta",
  type: "movie",
  available: true,
  ...over,
});

const ROWS: HomeRow[] = [
  row("addon:a:movie:top", { title: "Popular Movies", defaultTitle: "Popular Movies" }),
  row("list:l1", { title: "Watchlist", defaultTitle: "Watchlist", source: "list", addonName: null, type: null }),
  row("builtin:continue_watching", { title: "Continue Watching", defaultTitle: "Continue Watching", source: "builtin", addonName: null, type: null }),
  row("addon:k:movie:kids", { title: "Kids", defaultTitle: "Kids" }),
];

beforeEach(() => {
  vi.clearAllMocks();
  tmdbConfigured = true;
  accountOwnerForProfile.mockResolvedValue("owner-1");
  getAiConfig.mockResolvedValue({ url: "https://ai.example/v1", headers: {}, payload: { model: "m" } });
});

describe("extractJson", () => {
  it("reads a bare answer, and one wrapped in prose with brackets inside strings", () => {
    expect(extractJson('{"a":1}', "{")).toEqual({ a: 1 });
    expect(extractJson('Sure! {"summary":"moved } here","rows":[]} hope that helps}', "{")).toEqual({ summary: "moved } here", rows: [] });
  });

  it("says when the answer was cut off", () => {
    expect(() => extractJson('{"rows":[{"key":"a"', "{")).toThrow(/cut off/);
    expect(() => extractJson("no json", "[")).toThrow(AiAnswerError);
  });
});

describe("applyLayoutAnswer", () => {
  it("reorders, hides and renames as asked, then keeps the rows it left out as they were", () => {
    const { rows, summary } = applyLayoutAnswer(ROWS, {
      summary: "Continue Watching first.",
      rows: [
        { key: "builtin:continue_watching" },
        { key: "addon:a:movie:top", title: "  Trending  " },
        { key: "addon:k:movie:kids", hidden: true },
      ],
    });
    expect(rows.map((r) => r.key)).toEqual(["builtin:continue_watching", "addon:a:movie:top", "addon:k:movie:kids", "list:l1"]);
    expect(rows[1]!.title).toBe("Trending");
    expect(rows[1]!.defaultTitle).toBe("Popular Movies");
    expect(rows[2]!.hidden).toBe(true);
    expect(rows[3]).toEqual(ROWS[1]);
    expect(summary).toBe("Continue Watching first.");
  });

  it("can't invent a row, place one twice, or rename a list or built-in row", () => {
    const { rows } = applyLayoutAnswer(ROWS, {
      rows: [
        { key: "addon:made:up:row", title: "90s Sci-Fi" },
        { key: "list:l1", title: "Renamed list" },
        { key: "list:l1", hidden: true },
        { key: "builtin:continue_watching", title: "Resume" },
      ],
    });
    expect(rows.map((r) => r.key)).toEqual(["list:l1", "builtin:continue_watching", "addon:a:movie:top", "addon:k:movie:kids"]);
    expect(rows[0]).toEqual(ROWS[1]);
    expect(rows[1]!.title).toBe("Continue Watching");
  });

  it("refuses an answer that names none of the rows", () => {
    expect(() => applyLayoutAnswer(ROWS, { rows: [{ key: "nope:x" }] })).toThrow(AiAnswerError);
    expect(() => applyLayoutAnswer(ROWS, { summary: "x" })).toThrow(AiAnswerError);
  });

  it("caps a new name at the rename field's length", () => {
    const { rows } = applyLayoutAnswer(ROWS, { rows: [{ key: "addon:a:movie:top", title: "x".repeat(200) }] });
    expect(rows[0]!.title).toHaveLength(80);
  });
});

describe("applyDraft", () => {
  const renamed = row("addon:a:movie:top", { title: "Trending", defaultTitle: "Popular Movies" });

  it("reads a row sent without a title as its own name, so an unsaved reset holds", () => {
    const rows = applyDraft([renamed], [{ key: "addon:a:movie:top", hidden: false }]);
    expect(rows[0]!.title).toBe("Popular Movies");
  });

  it("keeps a stored name longer than the rename field allows", () => {
    const long = "x".repeat(200);
    const rows = applyDraft([renamed], [{ key: "addon:a:movie:top", hidden: false, title: long }]);
    expect(rows[0]!.title).toBe(long);
  });

  it("follows the draft's order and hidden rows, drops unknown keys, and keeps the rest", () => {
    const rows = applyDraft(ROWS, [{ key: "nope:x" }, { key: "list:l1", hidden: true, title: "Watchlist" }]);
    expect(rows.map((r) => [r.key, r.hidden])).toEqual([
      ["list:l1", true],
      ["addon:a:movie:top", false],
      ["builtin:continue_watching", false],
      ["addon:k:movie:kids", false],
    ]);
  });
});

describe("buildLayoutPrompt", () => {
  it("lists every row with whether it can be renamed, and the request", () => {
    const prompt = buildLayoutPrompt(ROWS, "Kids stuff last");
    expect(prompt).toContain('"key": "list:l1"');
    expect(prompt).toContain('"renamable": false');
    expect(prompt).toContain("Kids stuff last");
  });

  it("asks for a general tidy when nothing was typed", () => {
    expect(buildLayoutPrompt(ROWS, "  ")).toContain("Improve this Home screen");
  });

  it("tells the model what each Home folder row holds, so it can place it", () => {
    const rows = [...ROWS, row("collection:c1", { title: "Streaming", defaultTitle: "Streaming", source: "collection", addonName: null, type: null })];
    const prompt = buildLayoutPrompt(rows, "", new Map([["collection:c1", ["Netflix", "Max"]], ["addon:a:movie:top", ["ignored"]]]));
    const described = JSON.parse(prompt.slice(prompt.indexOf("["), prompt.indexOf("]\n") + 1)) as { key: string; folders?: string[] }[];
    expect(described.find((r) => r.key === "collection:c1")?.folders).toEqual(["Netflix", "Max"]);
    // Only folder rows list folders.
    expect(described.find((r) => r.key === "addon:a:movie:top")?.folders).toBeUndefined();
  });
});

describe("pins and hero rows", () => {
  const FOLDER_ROW = row("collection:c1", { title: "Streaming", defaultTitle: "Streaming", source: "collection", addonName: null, type: null });
  const rows = [...ROWS, FOLDER_ROW];
  const pins = { pinned: ["addon:k:movie:kids"], hero: ["addon:a:movie:top"] };

  it("offers pins and the hero only when the page can change them, saying which rows can take them", () => {
    const prompt = buildLayoutPrompt(rows, "pin streaming", undefined, pins);
    const described = JSON.parse(prompt.slice(prompt.indexOf("["), prompt.indexOf("]\n") + 1)) as Record<string, unknown>[];
    const byKey = (key: string) => described.find((r) => r.key === key)!;
    expect(byKey("addon:k:movie:kids")).toMatchObject({ pinnable: true, pinned: 1, inHero: false });
    expect(byKey("addon:a:movie:top")).toMatchObject({ pinnable: true, inHero: true });
    expect(byKey("collection:c1")).toMatchObject({ pinnable: true });
    expect(byKey("collection:c1").inHero).toBeUndefined();
    expect(byKey("list:l1").pinnable).toBeUndefined();
    expect(prompt).toContain('"pinned": ["optional"]');
    expect(buildLayoutPrompt(rows, "x")).not.toContain("pinnable");
  });

  it("keeps pins only for catalog and folder rows, and hero rows only for catalogs, each once", () => {
    const answer = {
      pinned: ["collection:c1", "list:l1", "addon:a:movie:top", "collection:c1", "made:up"],
      hero: ["addon:a:movie:top", "collection:c1"],
    };
    expect(readPinsAnswer(rows, answer, pins)).toEqual({
      pinned: ["collection:c1", "addon:a:movie:top"],
      hero: ["addon:a:movie:top"],
      dropped: 3,
    });
    // Left out means no change; not offered means none is read.
    expect(readPinsAnswer(rows, { rows: [] }, pins)).toEqual({ dropped: 0 });
    expect(readPinsAnswer(rows, answer, null)).toEqual({ dropped: 0 });
  });

  it("accepts an answer that only pins, and passes the pins on with what was dropped", async () => {
    callAiProvider.mockResolvedValue(JSON.stringify({ summary: "Pinned Streaming.", rows: [], pinned: ["collection:c1", "list:l1"] }));
    const result = await suggestHomeLayout("p1", rows, "pin my streaming row to the top", undefined, pins);
    expect(result.pinned).toEqual(["collection:c1"]);
    expect(result.hero).toBeUndefined();
    expect(result.rows).toEqual(rows);
    expect(result.summary).toContain("Pinned Streaming. One pin or hero row was left out");
  });
});

describe("the TV's own rows in the layout prompt", () => {
  it("says what they hold and lets an answer move and hide them", () => {
    const live = row("builtin:live_now", { title: "Live now", defaultTitle: "Live now", source: "builtin", addonName: null, type: null });
    expect(buildLayoutPrompt([...ROWS, live], "live sports first")).toContain("sports being played now");
    const { rows } = applyLayoutAnswer([...ROWS, live], { rows: [{ key: "builtin:live_now", hidden: true }] });
    expect(rows[0]).toMatchObject({ key: "builtin:live_now", hidden: true });
  });
});

describe("suggestHomeLayout", () => {
  it("asks the profile's own account's provider", async () => {
    callAiProvider.mockResolvedValue('{"summary":"ok","rows":[{"key":"list:l1"}]}');
    const result = await suggestHomeLayout("p1", ROWS, "Watchlist first");
    expect(accountOwnerForProfile).toHaveBeenCalledWith("p1");
    expect(getAiConfig).toHaveBeenCalledWith("owner-1");
    expect(result.rows[0]!.key).toBe("list:l1");
  });

  it("says so when the account has no provider", async () => {
    getAiConfig.mockResolvedValue(null);
    await expect(suggestHomeLayout("p1", ROWS, "")).rejects.toBeInstanceOf(AiNotConfiguredError);
    expect(callAiProvider).not.toHaveBeenCalled();
  });
});

describe("folder covers", () => {
  const FOLDERS = [
    { id: "f1", title: "Action" },
    { id: "f2", title: "Pixar" },
  ];

  it("keeps only folders that were asked about, at most three picks each", () => {
    const picks = readCoverAnswer(FOLDERS, [
      { id: "f1", picks: [{ title: "A" }, { title: "B", type: "series", year: 2001 }, { title: "C" }, { title: "D" }, { title: "" }] },
      { id: "other", picks: [{ title: "X" }] },
    ]);
    expect([...picks.keys()]).toEqual(["f1"]);
    expect(picks.get("f1")).toEqual([
      { title: "A", year: null, type: "movie" },
      { title: "B", year: 2001, type: "series" },
      { title: "C", year: null, type: "movie" },
    ]);
  });

  it("uses TMDB's artwork for the titles picked, preferring the year named, and skips ones without art", async () => {
    callAiProvider.mockResolvedValue(
      'Here: [{"id":"f1","picks":[{"title":"Mad Max: Fury Road","year":2015,"type":"movie"},{"title":"Unknown"}]},{"id":"f2","picks":[{"title":"Toy Story","year":1995}]}]'
    );
    search.mockImplementation(async (_type: string, title: string) => {
      if (title === "Mad Max: Fury Road") {
        return [
          { name: "Mad Max", year: 1979, poster: "https://img/old.jpg", background: "https://img/old-bg.jpg" },
          { name: "Mad Max: Fury Road", year: 2015, poster: "https://img/p.jpg", background: "https://img/bg.jpg" },
        ];
      }
      if (title === "Toy Story") return [{ name: "Toy Story", year: 1995, poster: null, background: null }];
      return [];
    });
    const covers = await suggestFolderCovers("p1", FOLDERS, "Genres");
    expect(covers).toEqual([
      { id: "f1", candidates: [{ name: "Mad Max: Fury Road", year: 2015, type: "movie", poster: "https://img/p.jpg", backdrop: "https://img/bg.jpg" }] },
      { id: "f2", candidates: [] },
    ]);
    expect(callAiProvider.mock.calls[0]![2]).toContain('row called "Genres"');
  });

  it("says TMDB failed when every lookup failed, instead of \"no artwork\"", async () => {
    callAiProvider.mockResolvedValue('[{"id":"f1","picks":[{"title":"A"},{"title":"B"}]}]');
    search.mockRejectedValue(new Error("TMDB 401"));
    await expect(suggestFolderCovers("p1", [FOLDERS[0]!], null)).rejects.toBeInstanceOf(ArtworkLookupError);
  });

  it("marks a folder whose lookups partly failed and found nothing, apart from one that found nothing", async () => {
    callAiProvider.mockResolvedValue(
      '[{"id":"f1","picks":[{"title":"Broken"},{"title":"Bare"}]},{"id":"f2","picks":[{"title":"Bare"}]},{"id":"f3","picks":[{"title":"Good"}]}]'
    );
    search.mockImplementation(async (_t: string, title: string) => {
      if (title === "Broken") throw new Error("TMDB 500");
      if (title === "Good") return [{ name: "Good", year: 2000, poster: "https://img/g.jpg", background: null }];
      return [{ name: "Bare", year: 2000, poster: null, background: null }];
    });
    const folders = [...FOLDERS, { id: "f3", title: "Drama" }];
    const covers = await suggestFolderCovers("p1", folders, null);
    expect(covers[0]).toEqual({ id: "f1", candidates: [], lookupFailed: true });
    expect(covers[1]).toEqual({ id: "f2", candidates: [] });
    expect(covers[2]!.candidates).toHaveLength(1);
    expect(covers[2]).not.toHaveProperty("lookupFailed");
  });

  it("keeps what was found when only some lookups failed", async () => {
    callAiProvider.mockResolvedValue('[{"id":"f1","picks":[{"title":"A"},{"title":"B"}]}]');
    search.mockImplementation(async (_t: string, title: string) => {
      if (title === "A") throw new Error("TMDB 500");
      return [{ name: "B", year: 2000, poster: "https://img/b.jpg", background: null }];
    });
    const covers = await suggestFolderCovers("p1", [FOLDERS[0]!], null);
    expect(covers[0]!.candidates.map((c) => c.name)).toEqual(["B"]);
  });
});

describe("new rows (#1649)", () => {
  const log = { warn: vi.fn(), info: vi.fn() } as never;
  const draft = (over: Record<string, unknown> = {}) => ({
    ref: "n1",
    title: "90s Sci-Fi",
    mediaType: "MOVIE" as const,
    genres: ["Science Fiction"],
    withoutGenres: [],
    yearFrom: 1990,
    yearTo: 1999,
    keywords: [],
    minRating: null,
    language: null,
    sort: "popular" as const,
    afterKey: null,
    ...over,
  });

  it("places a proposed row after the row the model put before it, and at the end when it wasn't placed", () => {
    const answer = {
      rows: [{ key: "builtin:continue_watching" }, { key: "new:n1" }, { key: "list:l1" }],
      create: [
        { ref: "n1", title: "90s Sci-Fi", mediaType: "movie", genres: ["Sci-Fi"], yearFrom: 1999, yearTo: 1990 },
        { ref: "n2", title: "Anime", mediaType: "tv", language: "JA", sort: "rating" },
      ],
    };
    const applied = applyLayoutAnswer(ROWS, answer);
    const drafts = readProposedRows(answer, applied.placements, applied.rows);
    expect(drafts.map((d) => [d.ref, d.afterKey])).toEqual([
      ["n1", "builtin:continue_watching"],
      ["n2", applied.rows.at(-1)!.key],
    ]);
    // Years given the wrong way round are swapped; the language is TMDB's lowercase code.
    expect(drafts[0]).toMatchObject({ yearFrom: 1990, yearTo: 1999, mediaType: "MOVIE" });
    expect(drafts[1]).toMatchObject({ mediaType: "TV", language: "ja", sort: "rating" });
    // The placeholder never becomes a row of the layout.
    expect(applied.rows.some((r) => r.key.startsWith("new:"))).toBe(false);
  });

  it("proposes at most three rows, each with a title and a media type", () => {
    const create = [
      { title: "No type" },
      { title: "", mediaType: "movie" },
      ...[1, 2, 3, 4].map((n) => ({ ref: `r${n}`, title: `Row ${n}`, mediaType: "movie", genres: ["Drama"] })),
    ];
    const drafts = readProposedRows({ rows: [], create }, new Map(), ROWS);
    expect(drafts.map((d) => d.title)).toEqual(["Row 1", "Row 2", "Row 3"]);
  });

  it("accepts an answer that only proposes rows", () => {
    const applied = applyLayoutAnswer(ROWS, { rows: [{ key: "new:n1" }], create: [{ ref: "n1", title: "x", mediaType: "movie" }] });
    expect(applied.rows).toEqual(ROWS);
    expect(applied.placements.get("n1")).toBeNull();
  });

  it("turns genre names, years and keywords into a Discover source", async () => {
    searchEntities.mockResolvedValue([{ id: 7, name: "Cyberpunk Noir" }, { id: 12190, name: "cyberpunk" }]);
    const row = await resolveProposedRow(draft({ keywords: ["Cyberpunk"] }), { searchEntities });
    expect(row).toEqual({
      ref: "n1",
      title: "90s Sci-Fi",
      afterKey: null,
      description: "Films · Sci-Fi · 1990–1999 · about cyberpunk · most popular first",
      rules: {
        mediaType: "MOVIE",
        sortBy: "popularity.desc",
        filters: { withGenres: "878", releaseDateGte: "1990-01-01", releaseDateLte: "1999-12-31", withKeywords: "12190" },
      },
    });
    expect(searchEntities).toHaveBeenCalledWith("keyword", "Cyberpunk");
  });

  it("uses the show genre ids for shows, and says when TMDB has no such genre", async () => {
    const shows = await resolveProposedRow(draft({ mediaType: "TV", genres: ["Sci-Fi", "Fantasy"], sort: "newest" }), { searchEntities });
    expect(typeof shows !== "string" && shows.rules).toMatchObject({
      sortBy: "first_air_date.desc",
      filters: { withGenres: "10765" },
    });
    // Newest first with no upper year saves no "today" cutoff: it is worked out each time the list resolves.
    const open = await resolveProposedRow(draft({ yearTo: null, sort: "newest" }), { searchEntities });
    expect(typeof open !== "string" && open.rules.sortBy).toBe("primary_release_date.desc");
    expect(typeof open !== "string" && open.rules.filters?.releaseDateLte).toBeUndefined();
    expect(await resolveProposedRow(draft({ mediaType: "TV", genres: ["Horror"] }), { searchEntities })).toMatch(/no Horror genre for shows/);
    expect(await resolveProposedRow(draft({ genres: ["Spaghetti"] }), { searchEntities })).toMatch(/no “Spaghetti” genre/);
  });

  it("asks for enough votes when sorting by rating", async () => {
    const row = await resolveProposedRow(draft({ sort: "rating", minRating: 7 }), { searchEntities });
    expect(typeof row !== "string" && row.rules.filters).toMatchObject({ voteAverageGte: 7, voteCountGte: 200 });
    expect(typeof row !== "string" && row.rules.sortBy).toBe("vote_average.desc");
  });

  it("refuses a row with no filter, or whose keywords TMDB doesn't know", async () => {
    expect(await resolveProposedRow(draft({ genres: [], yearFrom: null, yearTo: null }), { searchEntities })).toMatch(/at least one filter/);
    searchEntities.mockResolvedValue([]);
    expect(await resolveProposedRow(draft({ keywords: ["qwzx"] }), { searchEntities })).toMatch(/no keyword like/);
  });

  it("refuses a row when any one of its keywords is unknown, naming it", async () => {
    searchEntities.mockResolvedValueOnce([{ id: 12190, name: "cyberpunk" }]).mockResolvedValueOnce([]);
    expect(await resolveProposedRow(draft({ keywords: ["cyberpunk", "qwzx"] }), { searchEntities })).toMatch(/no keyword like “qwzx”/);
  });

  it("keeps proposed rows in the order the layout placed them, even in the same place", () => {
    const answer = {
      rows: [{ key: "builtin:continue_watching" }, { key: "new:b" }, { key: "new:a" }],
      create: [
        { ref: "a", title: "A", mediaType: "movie", genres: ["Drama"] },
        { ref: "c", title: "C", mediaType: "movie", genres: ["Drama"] },
        { ref: "b", title: "B", mediaType: "movie", genres: ["Drama"] },
      ],
    };
    const applied = applyLayoutAnswer(ROWS, answer);
    const drafts = readProposedRows(answer, applied.placements, applied.rows);
    expect(drafts.map((d) => [d.ref, d.afterKey])).toEqual([
      ["b", "builtin:continue_watching"],
      ["a", "builtin:continue_watching"],
      ["c", applied.rows.at(-1)!.key],
    ]);
  });

  it("checks rules as a hand-made Discover source and smart list are checked", () => {
    expect(checkProposedRules({ mediaType: "MOVIE", filters: { withGenres: "878" } })).toEqual({ mediaType: "MOVIE", filters: { withGenres: "878" } });
    // validateSource: filters must be an object.
    expect(checkProposedRules({ mediaType: "MOVIE", filters: "878" })).toMatch(/filters must be an object/);
    // parseSmartRules: a media type and TMDB's sort keys.
    expect(checkProposedRules({ mediaType: "PODCAST", filters: { withGenres: "1" } })).toMatch(/MOVIE or TV/);
    expect(checkProposedRules({ mediaType: "TV", sortBy: "drop table", filters: { withGenres: "1" } })).toMatch(/sortBy/);
    expect(checkProposedRules({ mediaType: "TV", filters: { voteAverageGte: "high" } })).toMatch(/must be a number/);
    // A filter that is only spaces filters nothing; a number, even 0, does.
    expect(checkProposedRules({ mediaType: "MOVIE", filters: { withGenres: " " } })).toMatch(/at least one filter/);
    expect(checkProposedRules({ mediaType: "MOVIE", filters: { voteAverageGte: 0 } })).not.toBeTypeOf("string");
  });

  it("suggests new rows alongside the layout, and names the ones it couldn't make", async () => {
    callAiProvider.mockResolvedValue(
      JSON.stringify({
        summary: "Added a 90s sci-fi row.",
        rows: [{ key: "builtin:continue_watching" }, { key: "new:a" }],
        create: [
          { ref: "a", title: "90s Sci-Fi", mediaType: "movie", genres: ["Sci-Fi"], yearFrom: 1990, yearTo: 1999 },
          { ref: "b", title: "Scary shows", mediaType: "tv", genres: ["Horror"] },
        ],
      })
    );
    const result = await suggestHomeLayout("p1", ROWS, "a 90s sci-fi row");
    expect(result.newRows.map((r) => [r.title, r.afterKey])).toEqual([["90s Sci-Fi", "builtin:continue_watching"]]);
    expect(result.summary).toMatch(/^Added a 90s sci-fi row\. Couldn't propose “Scary shows”/);
  });

  it("proposes no rows without a TMDB key, and says so", async () => {
    tmdbConfigured = false;
    callAiProvider.mockResolvedValue(
      JSON.stringify({ summary: "ok", rows: [{ key: "list:l1" }], create: [{ ref: "a", title: "x", mediaType: "movie", genres: ["Drama"] }] })
    );
    const result = await suggestHomeLayout("p1", ROWS, "");
    expect(result.newRows).toEqual([]);
    expect(result.summary).toMatch(/need a TMDB key/);
  });

  describe("createProposedRows", () => {
    // The lists and KV rows the transaction sees, kept between calls as the database would.
    let lists: Map<string, { id: string; name: string; profileId: string }>;
    let kv: Map<string, string>;
    beforeEach(() => {
      let n = 0;
      lists = new Map();
      kv = new Map();
      listCreate.mockImplementation((args: { data: { name: string; profileId: string } }) => {
        const list = { id: `id-${++n}`, name: args.data.name, profileId: args.data.profileId };
        lists.set(list.id, list);
        return { id: list.id, name: list.name };
      });
      const tx = {
        list: {
          create: (...a: unknown[]) => listCreate(...a),
          findMany: async ({ where }: { where: { id: { in: string[] }; profileId: string } }) =>
            [...lists.values()].filter((l) => where.id.in.includes(l.id) && l.profileId === where.profileId).map(({ id, name }) => ({ id, name })),
        },
        kV: {
          createMany: async ({ data }: { data: { key: string; value: string }[] }) => {
            const fresh = data.filter((row) => !kv.has(row.key));
            fresh.forEach((row) => kv.set(row.key, row.value));
            return { count: fresh.length };
          },
          findUnique: async ({ where }: { where: { key: string } }) => (kv.has(where.key) ? { key: where.key, value: kv.get(where.key)! } : null),
          update: async ({ where, data }: { where: { key: string }; data: { value: string } }) => kv.set(where.key, data.value),
        },
        $executeRaw: async () => 0,
      };
      transaction.mockImplementation(async (fn: (t: typeof tx) => unknown) => fn(tx));
      kvDeleteMany.mockResolvedValue({ count: 0 });
      resolveSmartList.mockResolvedValue(undefined);
    });

    // #1652: the answer to a confirmation can be lost after its lists were made.
    it("answers a repeated confirmation with the lists the first one made, making no second set", async () => {
      const rows = [
        { title: "90s Sci-Fi", rules: { mediaType: "MOVIE", filters: { withGenres: "878" } } },
        { title: "Anime", rules: { mediaType: "TV", filters: { withGenres: "16" } } },
      ];
      const first = await createProposedRows("p1", rows, log, "confirm-1234");
      const again = await createProposedRows("p1", rows, log, "confirm-1234");
      expect(listCreate).toHaveBeenCalledTimes(2);
      expect(again).toEqual(first);
      expect(again.map((row) => row.key)).toEqual(["list:id-1", "list:id-2"]);

      // A list deleted since isn't brought back; another confirmation makes its own.
      lists.delete("id-1");
      expect((await createProposedRows("p1", rows, log, "confirm-1234")).map((row) => row.key)).toEqual(["list:id-2"]);
      await createProposedRows("p1", rows, log, "confirm-5678");
      expect(listCreate).toHaveBeenCalledTimes(4);
      // Another profile's id is its own.
      await createProposedRows("p2", rows, log, "confirm-1234");
      expect(listCreate).toHaveBeenCalledTimes(6);
    });

    it("makes a fresh set each time when the page sends no id", async () => {
      const rows = [{ title: "x", rules: { mediaType: "TV", filters: { withGenres: "16" } } }];
      await createProposedRows("p1", rows, log);
      await createProposedRows("p1", rows, log);
      expect(listCreate).toHaveBeenCalledTimes(2);
      expect(kv.size).toBe(0);
    });

    it("makes each confirmed row a smart list on the profile, filled before answering", async () => {
      const rows = await createProposedRows(
        "p1",
        [{ title: " 90s Sci-Fi ", description: "Films · Sci-Fi", rules: { mediaType: "MOVIE", filters: { withGenres: "878" } } }],
        log
      );
      expect(listCreate).toHaveBeenCalledWith({
        data: { name: "90s Sci-Fi", kind: "smart", profileId: "p1", description: "Films · Sci-Fi", rules: { mediaType: "MOVIE", filters: { withGenres: "878" } } },
        select: { id: true, name: true },
      });
      expect(resolveSmartList).toHaveBeenCalledWith("id-1", log);
      expect(rows).toEqual([
        { key: "list:id-1", title: "90s Sci-Fi", defaultTitle: "90s Sci-Fi", hidden: false, source: "list", addonName: null, type: null, available: true },
      ]);
    });

    it("checks every row again before making any", async () => {
      await expect(
        createProposedRows(
          "p1",
          [
            { title: "Fine", rules: { mediaType: "MOVIE", filters: { withGenres: "878" } } },
            { title: "Everything", rules: { mediaType: "MOVIE" } },
          ],
          log
        )
      ).rejects.toBeInstanceOf(NewRowError);
      expect(listCreate).not.toHaveBeenCalled();
    });

    it("keeps a list whose first fill failed: its first read tries again", async () => {
      resolveSmartList.mockRejectedValue(new Error("TMDB down"));
      const rows = await createProposedRows("p1", [{ title: "x", rules: { mediaType: "TV", filters: { withGenres: "16" } } }], log);
      expect(rows).toHaveLength(1);
    });

    it("makes nothing without a TMDB key", async () => {
      tmdbConfigured = false;
      await expect(createProposedRows("p1", [{ title: "x", rules: { mediaType: "TV", filters: { withGenres: "16" } } }], log)).rejects.toThrow();
      expect(listCreate).not.toHaveBeenCalled();
    });
  });
});

describe("TV display settings (#1648)", () => {
  it("offers only the allowlisted settings, with their values, and the request", () => {
    const prompt = buildTvSettingsPrompt({}, "bigger cards, no trailers on focus");
    expect(prompt).toContain('"layout_settings.poster_card_width_dp"');
    expect(prompt).toContain("bigger cards, no trailers on focus");
    expect(prompt).not.toContain("player_settings");
    expect(prompt).not.toContain("continue_watching_sort_mode");
  });

  it("keeps only allowed changes from the profile's own provider, and says what it left out", async () => {
    callAiProvider.mockResolvedValue(
      JSON.stringify({
        summary: "Bigger cards and no trailer previews.",
        changes: [
          { id: "layout_settings.poster_card_width_dp", value: 140 },
          { id: "layout_settings.focused_poster_backdrop_trailer_enabled", value: false },
          { id: "player_settings.stream_auto_play_next_episode_enabled", value: false },
          { id: "layout_settings.continue_watching_sort_mode", value: "STREAMING_STYLE" },
        ],
      })
    );
    const start = { features: { layout_settings: { focused_poster_backdrop_trailer_enabled: { type: "boolean", value: true } } } };
    const result = await suggestTvSettings("p1", start, "bigger cards, no trailers on focus");
    expect(accountOwnerForProfile).toHaveBeenCalledWith("p1");
    expect(result.changes).toEqual([
      { id: "layout_settings.poster_card_width_dp", value: 140 },
      { id: "layout_settings.focused_poster_backdrop_trailer_enabled", value: false },
    ]);
    expect(result.summary).toContain("Bigger cards");
    expect(result.summary).toContain("2 suggested changes were left out");
  });

  it("refuses an answer with no changes list, and needs a provider", async () => {
    callAiProvider.mockResolvedValue('{"summary":"hi"}');
    await expect(suggestTvSettings("p1", {}, "x")).rejects.toBeInstanceOf(AiAnswerError);
    getAiConfig.mockResolvedValue(null);
    await expect(suggestTvSettings("p1", {}, "x")).rejects.toBeInstanceOf(AiNotConfiguredError);
  });
});
