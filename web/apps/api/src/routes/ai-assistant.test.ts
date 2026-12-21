import { beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { HomeRow } from "../lib/home-layout.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const getProfileDocument = vi.fn();
const loadHomeRowContext = vi.fn();
const suggestHomeLayout = vi.fn();
const suggestFolderCovers = vi.fn();
const createProposedRows = vi.fn();
const suggestTvSettings = vi.fn();
const generateFolderCovers = vi.fn();
const suggestHomeFolders = vi.fn();
let helping = false;

vi.mock("../lib/profile.js", () => ({
  resolveProfileParam: async (request: { profileId?: string; helpChangeSessionId?: string }) => {
    request.profileId = PROFILE_ID;
    if (helping) request.helpChangeSessionId = "help-1";
  },
}));
vi.mock("../lib/profile-document.js", () => ({ getProfileDocument: (...a: unknown[]) => getProfileDocument(...a) }));
vi.mock("../lib/home-layout.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/home-layout.js")>()),
  loadHomeRowContext: (...a: unknown[]) => loadHomeRowContext(...a),
}));
vi.mock("../lib/prisma.js", () => ({ prisma: {} }));
vi.mock("../lib/ai-assistant.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/ai-assistant.js")>()),
  suggestHomeLayout: (...a: unknown[]) => suggestHomeLayout(...a),
  suggestFolderCovers: (...a: unknown[]) => suggestFolderCovers(...a),
  createProposedRows: (...a: unknown[]) => createProposedRows(...a),
  suggestTvSettings: (...a: unknown[]) => suggestTvSettings(...a),
}));

vi.mock("../lib/folder-assistant.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/folder-assistant.js")>()),
  suggestHomeFolders: (...a: unknown[]) => suggestHomeFolders(...a),
}));

vi.mock("../lib/image-generation.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/image-generation.js")>()),
  generateFolderCovers: (...a: unknown[]) => generateFolderCovers(...a),
}));

const buildApp = () => buildRouteApp(() => import("./ai-assistant.js"), {}, { kind: "session" } as never);

const source = (key: string, title: string) => ({ key, title, source: "addon" as const, addonName: "A", type: "movie", available: true });

beforeEach(() => {
  vi.clearAllMocks();
  helping = false;
  getProfileDocument.mockResolvedValue({ document: { rows: [{ key: "addon:a:movie:two", hidden: false }] }, version: 3, updatedAt: new Date() });
  loadHomeRowContext.mockResolvedValue({
    sources: [source("addon:a:movie:one", "One"), source("addon:a:movie:two", "Two")],
    installedAddonIds: new Set(["a"]),
    hasUnidentifiedAddon: false,
    listIds: new Set(),
    collectionIds: null,
  });
  suggestHomeLayout.mockImplementation(async (_p: string, rows: HomeRow[]) => ({ rows, summary: "done" }));
});

const url = `/profiles/${PROFILE_ID}/home-layout/assistant`;

describe("POST /profiles/:id/home-layout/assistant", () => {
  it("suggests from the stored layout, and saves nothing", async () => {
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: { instruction: "tidy" } });
    expect(res.statusCode).toBe(200);
    const [profileId, rows, instruction] = suggestHomeLayout.mock.calls[0]!;
    expect(profileId).toBe(PROFILE_ID);
    expect((rows as HomeRow[]).map((r) => r.key)).toEqual(["addon:a:movie:two", "addon:a:movie:one"]);
    expect(instruction).toBe("tidy");
    expect(res.json().summary).toBe("done");
  });

  it("builds on the page's unsaved order, but only with rows the profile has", async () => {
    const app = await buildApp();
    await app.inject({
      method: "POST",
      url,
      payload: { rows: [{ key: "addon:a:movie:one", hidden: true }, { key: "addon:made:up:x" }] },
    });
    const rows = suggestHomeLayout.mock.calls[0]![1] as HomeRow[];
    expect(rows.map((r) => [r.key, r.hidden])).toEqual([["addon:a:movie:one", true], ["addon:a:movie:two", false]]);
  });

  it("reads the draft as a whole layout: a row without a title has its own name again", async () => {
    getProfileDocument.mockResolvedValue({ document: { rows: [{ key: "addon:a:movie:one", hidden: false, title: "Renamed" }] }, version: 3, updatedAt: new Date() });
    const app = await buildApp();
    await app.inject({ method: "POST", url, payload: { rows: [{ key: "addon:a:movie:one", hidden: false }] } });
    const rows = suggestHomeLayout.mock.calls[0]![1] as HomeRow[];
    expect(rows[0]!.title).toBe("One");
  });

  it("says when no provider is set up", async () => {
    const { AiNotConfiguredError } = await import("../lib/ai-assistant.js");
    suggestHomeLayout.mockRejectedValue(new AiNotConfiguredError());
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: {} });
    expect(res.statusCode).toBe(409);
    expect(res.json().code).toBe("ai_not_configured");
  });

  it("doesn't echo what a failing provider said", async () => {
    suggestHomeLayout.mockRejectedValue(new Error("connect ECONNREFUSED 10.0.0.5:22"));
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: {} });
    expect(res.statusCode).toBe(502);
    expect(res.body).not.toContain("10.0.0.5");
  });

  it("refuses someone helping from another account", async () => {
    helping = true;
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: {} });
    expect(res.statusCode).toBe(403);
    expect(suggestHomeLayout).not.toHaveBeenCalled();
  });

  it("refuses an instruction over the limit", async () => {
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: { instruction: "x".repeat(1001) } });
    expect(res.statusCode).toBe(400);
  });
});

describe("POST /profiles/:id/home-layout/assistant with pins", () => {
  it("passes on the page's pins and hero rows, only for rows the profile has", async () => {
    const app = await buildApp();
    await app.inject({ method: "POST", url, payload: { pinned: ["addon:a:movie:two", "addon:gone:movie:x"], hero: ["addon:a:movie:one"] } });
    expect(suggestHomeLayout.mock.calls[0]![4]).toEqual({ pinned: ["addon:a:movie:two"], hero: ["addon:a:movie:one"] });
  });

  it("offers no pins when the page didn't send them", async () => {
    const app = await buildApp();
    await app.inject({ method: "POST", url, payload: {} });
    expect(suggestHomeLayout.mock.calls[0]![4]).toBeNull();
  });
});

describe("POST /profiles/:id/home-layout/assistant with folder rows", () => {
  it("passes on what each folder row holds", async () => {
    const folderTitles = new Map([["collection:c1", ["Netflix"]]]);
    loadHomeRowContext.mockResolvedValue({
      sources: [{ key: "collection:c1", title: "Streaming", source: "collection", addonName: null, type: null, available: true }],
      installedAddonIds: new Set(),
      hasUnidentifiedAddon: false,
      listIds: new Set(),
      collectionIds: new Set(["c1"]),
      folderTitles,
    });
    getProfileDocument.mockResolvedValue(null);
    const app = await buildApp();
    await app.inject({ method: "POST", url, payload: {} });
    expect(suggestHomeLayout.mock.calls[0]![3]).toBe(folderTitles);
  });
});

describe("POST /profiles/:id/collections/assistant", () => {
  const foldersUrl = `/profiles/${PROFILE_ID}/collections/assistant`;

  it("suggests from the page's folder rows and the request, and saves nothing", async () => {
    suggestHomeFolders.mockResolvedValue({ summary: "done", rows: [], additions: [] });
    const app = await buildApp();
    const res = await app.inject({
      method: "POST",
      url: foldersUrl,
      payload: { instruction: " genres ", rows: [{ id: "r1", title: " ", folders: ["Action", " ", " Comedy "] }] },
    });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ summary: "done", rows: [], additions: [] });
    expect(suggestHomeFolders).toHaveBeenCalledWith(
      PROFILE_ID,
      [{ id: "r1", title: "Folder row", folders: [{ title: "Action" }, { title: "Comedy" }] }],
      "genres"
    );
  });

  it("takes folders with their ids and sources", async () => {
    suggestHomeFolders.mockResolvedValue({ summary: "done", rows: [], additions: [], edits: [] });
    const app = await buildApp();
    const res = await app.inject({
      method: "POST",
      url: foldersUrl,
      payload: { rows: [{ id: "r1", title: "Genres", folders: [{ id: "f1", title: " Action ", sources: ["TMDB movies: Action"] }, { title: " " }] }] },
    });
    expect(res.statusCode).toBe(200);
    expect(suggestHomeFolders.mock.calls[0]![1]).toEqual([
      { id: "r1", title: "Genres", folders: [{ id: "f1", title: "Action", sources: ["TMDB movies: Action"] }] },
    ]);
  });

  it("says when no provider is set up, and refuses someone helping", async () => {
    const { AiNotConfiguredError } = await import("../lib/ai-assistant.js");
    suggestHomeFolders.mockRejectedValue(new AiNotConfiguredError());
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: foldersUrl, payload: { instruction: "x" } });
    expect(res.statusCode).toBe(409);
    expect(res.json().code).toBe("ai_not_configured");
    helping = true;
    const refused = await (await buildApp()).inject({ method: "POST", url: foldersUrl, payload: {} });
    expect(refused.statusCode).toBe(403);
  });

  it("refuses an instruction over the limit", async () => {
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: foldersUrl, payload: { instruction: "x".repeat(1001) } });
    expect(res.statusCode).toBe(400);
    expect(suggestHomeFolders).not.toHaveBeenCalled();
  });
});

describe("POST /profiles/:id/collections/cover-suggestions", () => {
  const coversUrl = `/profiles/${PROFILE_ID}/collections/cover-suggestions`;

  it("returns the suggestions for the folders sent", async () => {
    suggestFolderCovers.mockResolvedValue([{ id: "f1", candidates: [] }]);
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: coversUrl, payload: { rowTitle: " Genres ", folders: [{ id: "f1", title: "Action" }] } });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ covers: [{ id: "f1", candidates: [] }] });
    expect(suggestFolderCovers).toHaveBeenCalledWith(PROFILE_ID, [{ id: "f1", title: "Action" }], "Genres");
  });

  it("tells a failed TMDB lookup apart from finding nothing", async () => {
    const { ArtworkLookupError } = await import("../lib/ai-assistant.js");
    suggestFolderCovers.mockRejectedValue(new ArtworkLookupError());
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: coversUrl, payload: { folders: [{ id: "f1", title: "Action" }] } });
    expect(res.statusCode).toBe(502);
    expect(res.json().code).toBe("tmdb_failed");
  });

  it("asks for at most twelve folders at once", async () => {
    const app = await buildApp();
    const folders = Array.from({ length: 13 }, (_, i) => ({ id: `f${i}`, title: "T" }));
    const res = await app.inject({ method: "POST", url: coversUrl, payload: { folders } });
    expect(res.statusCode).toBe(400);
  });
});

describe("POST /profiles/:id/home-layout/assistant/rows", () => {
  const rowsUrl = `/profiles/${PROFILE_ID}/home-layout/assistant/rows`;
  const rules = { mediaType: "MOVIE", filters: { withGenres: "878" } };

  it("makes the confirmed rows on the profile and answers with them as Home rows", async () => {
    const made = [{ key: "list:x", title: "90s Sci-Fi", defaultTitle: "90s Sci-Fi", hidden: false, source: "list", addonName: null, type: null, available: true }];
    createProposedRows.mockResolvedValue(made);
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: rowsUrl, payload: { rows: [{ title: "90s Sci-Fi", rules }] } });
    expect(res.statusCode).toBe(201);
    expect(res.json()).toEqual({ rows: made });
    expect(createProposedRows.mock.calls[0]!.slice(0, 2)).toEqual([PROFILE_ID, [{ title: "90s Sci-Fi", rules }]]);
  });

  it("passes the confirmation's id on, and refuses one that isn't an id", async () => {
    createProposedRows.mockResolvedValue([]);
    const app = await buildApp();
    const ok = await app.inject({ method: "POST", url: rowsUrl, payload: { requestId: "3f1c-9a2b-77de", rows: [{ title: "x", rules }] } });
    expect(ok.statusCode).toBe(201);
    expect(createProposedRows.mock.calls[0]![3]).toBe("3f1c-9a2b-77de");
    const bad = await app.inject({ method: "POST", url: rowsUrl, payload: { requestId: "x y", rows: [{ title: "x", rules }] } });
    expect(bad.statusCode).toBe(400);
  });

  it("says why a row can't be made", async () => {
    const { NewRowError } = await import("../lib/ai-assistant.js");
    createProposedRows.mockRejectedValue(new NewRowError("rows[0]: A new row needs at least one filter"));
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: rowsUrl, payload: { rows: [{ title: "x", rules: { mediaType: "MOVIE" } }] } });
    expect(res.statusCode).toBe(400);
    expect(res.json()).toEqual({ error: "rows[0]: A new row needs at least one filter", code: "invalid_row" });
  });

  it("makes at most three rows at once, each with a title and rules", async () => {
    const app = await buildApp();
    const four = Array.from({ length: 4 }, () => ({ title: "x", rules }));
    expect((await app.inject({ method: "POST", url: rowsUrl, payload: { rows: four } })).statusCode).toBe(400);
    expect((await app.inject({ method: "POST", url: rowsUrl, payload: { rows: [{ title: "x" }] } })).statusCode).toBe(400);
    expect(createProposedRows).not.toHaveBeenCalled();
  });

  it("refuses someone helping from another account", async () => {
    helping = true;
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: rowsUrl, payload: { rows: [{ title: "x", rules }] } });
    expect(res.statusCode).toBe(403);
    expect(createProposedRows).not.toHaveBeenCalled();
  });
});

describe("POST /profiles/:id/tv-settings/assistant (#1648)", () => {
  const settingsUrl = `/profiles/${PROFILE_ID}/tv-settings/assistant`;

  beforeEach(() => {
    getProfileDocument.mockResolvedValue({
      document: { features: { layout_settings: { poster_card_width_dp: { type: "int", value: 104 } } } },
      version: 2,
      updatedAt: new Date(),
    });
    suggestTvSettings.mockResolvedValue({ summary: "done", changes: [] });
  });

  it("builds on the stored settings and the page's allowed unsaved values, and saves nothing", async () => {
    const app = await buildApp();
    const res = await app.inject({
      method: "POST",
      url: settingsUrl,
      payload: {
        instruction: "bigger cards",
        values: {
          "trailer_settings.trailer_delay_seconds": 5,
          // Not the assistant's to change, or not a value the form takes: ignored.
          "player_settings.stream_auto_play_next_episode_enabled": false,
          "layout_settings.poster_card_corner_radius_dp": 7,
        },
      },
    });
    expect(res.statusCode).toBe(200);
    expect(getProfileDocument).toHaveBeenCalledWith(PROFILE_ID, "tv-settings");
    const [profileId, document, instruction] = suggestTvSettings.mock.calls[0]!;
    expect(profileId).toBe(PROFILE_ID);
    expect(instruction).toBe("bigger cards");
    const features = (document as { features: Record<string, Record<string, { value: unknown }>> }).features;
    expect(features.layout_settings!.poster_card_width_dp!.value).toBe(104);
    expect(features.trailer_settings!.trailer_delay_seconds!.value).toBe(5);
    expect(features.player_settings).toBeUndefined();
    expect(features.layout_settings!.poster_card_corner_radius_dp).toBeUndefined();
    expect(res.json()).toEqual({ summary: "done", changes: [] });
  });

  it("needs a request", async () => {
    const app = await buildApp();
    expect((await app.inject({ method: "POST", url: settingsUrl, payload: { instruction: "  " } })).statusCode).toBe(400);
    expect((await app.inject({ method: "POST", url: settingsUrl, payload: {} })).statusCode).toBe(400);
    expect(suggestTvSettings).not.toHaveBeenCalled();
  });

  it("refuses someone helping from another account", async () => {
    helping = true;
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: settingsUrl, payload: { instruction: "x" } });
    expect(res.statusCode).toBe(403);
    expect(suggestTvSettings).not.toHaveBeenCalled();
  });

  it("says when no AI provider is set up", async () => {
    const { AiNotConfiguredError } = await import("../lib/ai-assistant.js");
    suggestTvSettings.mockRejectedValue(new AiNotConfiguredError());
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: settingsUrl, payload: { instruction: "x" } });
    expect(res.statusCode).toBe(409);
    expect(res.json().code).toBe("ai_not_configured");
  });
});

describe("POST /profiles/:id/collections/cover-images/generate (#1647)", () => {
  const generateUrl = `/profiles/${PROFILE_ID}/collections/cover-images/generate`;
  const covers = { covers: [{ id: "a", path: "/images/covers/a.jpg" }], remainingToday: 18 };

  it("makes covers for the folder's name and tile", async () => {
    generateFolderCovers.mockResolvedValue(covers);
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: generateUrl, payload: { title: " Cosy ", shape: "POSTER", rowTitle: " " } });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual(covers);
    expect(generateFolderCovers).toHaveBeenCalledWith(PROFILE_ID, "Cosy", "POSTER", null);
  });

  it("needs a name and a tile's shape", async () => {
    const app = await buildApp();
    expect((await app.inject({ method: "POST", url: generateUrl, payload: { title: "  ", shape: "POSTER" } })).statusCode).toBe(400);
    expect((await app.inject({ method: "POST", url: generateUrl, payload: { title: "x", shape: "ROUND" } })).statusCode).toBe(400);
    expect(generateFolderCovers).not.toHaveBeenCalled();
  });

  it("refuses someone helping from another account: the images are billed to this one", async () => {
    helping = true;
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url: generateUrl, payload: { title: "x", shape: "POSTER" } });
    expect(res.statusCode).toBe(403);
    expect(generateFolderCovers).not.toHaveBeenCalled();
  });

  it("says why no covers were made", async () => {
    const { ImageGenerationNotConfiguredError, ImageQuotaError, ImageProviderError } = await import("../lib/image-generation.js");
    const cases = [
      [new ImageGenerationNotConfiguredError(), 409, "image_generation_not_configured"],
      [new ImageQuotaError(), 429, "image_quota"],
      [new ImageProviderError("The image-generation provider answered with an error (401)."), 502, "image_generation_failed"],
    ] as const;
    for (const [error, status, code] of cases) {
      generateFolderCovers.mockRejectedValueOnce(error);
      const app = await buildApp();
      const res = await app.inject({ method: "POST", url: generateUrl, payload: { title: "x", shape: "SQUARE" } });
      expect(res.statusCode).toBe(status);
      expect(res.json().code).toBe(code);
    }
  });
});
