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
vi.mock("./tmdb-client.js", () => ({ getTmdb: async () => ({ searchArtwork: (...a: unknown[]) => search(...a) }) }));

const {
  AiAnswerError,
  AiNotConfiguredError,
  ArtworkLookupError,
  applyDraft,
  applyLayoutAnswer,
  buildLayoutPrompt,
  extractJson,
  readCoverAnswer,
  suggestFolderCovers,
  suggestHomeLayout,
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
