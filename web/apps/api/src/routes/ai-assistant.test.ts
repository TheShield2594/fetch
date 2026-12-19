import { beforeEach, describe, expect, it, vi } from "vitest";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { HomeRow } from "../lib/home-layout.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const getProfileDocument = vi.fn();
const loadHomeRowContext = vi.fn();
const suggestHomeLayout = vi.fn();
const suggestFolderCovers = vi.fn();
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
