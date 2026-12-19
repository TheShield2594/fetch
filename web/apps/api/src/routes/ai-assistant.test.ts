import { beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { HomeRow } from "../lib/home-layout.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const getProfileDocument = vi.fn();
const loadHomeRowContext = vi.fn();
const suggestHomeLayout = vi.fn();
const suggestFolderCovers = vi.fn();
const createProposedRows = vi.fn();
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
