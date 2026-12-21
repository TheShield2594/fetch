import { beforeEach, describe, expect, it, vi } from "vitest";

const request = vi.fn();
vi.mock("./client", () => ({ request: (...a: unknown[]) => request(...a) }));

const { tvApi } = await import("./tv");
const { SMART_LIST_RESOLVE_TIMEOUT_MS } = await import("./lists");

// The server gives the account's AI provider up to 60 seconds (callAiProvider).
const SERVER_AI_DEADLINE_MS = 60_000;

describe("AI helper calls", () => {
  beforeEach(() => request.mockReset().mockResolvedValue({}));

  it("wait longer than the server waits for the AI provider", async () => {
    await tvApi.suggestHomeLayout("p1", "tidy", []);
    await tvApi.suggestFolderCovers("p1", [{ id: "f1", title: "Action" }]);
    const [layout, covers] = request.mock.calls.map((call) => (call[1] as { timeoutMs: number }).timeoutMs);
    expect(layout).toBeGreaterThan(SERVER_AI_DEADLINE_MS);
    // The cover lookups on TMDB come after the provider's answer.
    expect(covers).toBeGreaterThan(layout!);
  });

  it("waits for new rows to be filled from TMDB, as making a smart list does", async () => {
    const rules = { mediaType: "MOVIE" as const, filters: { withGenres: "878" } };
    await tvApi.createSuggestedRows("p1", [{ title: "90s Sci-Fi", description: "Films", rules }]);
    const [path, init] = request.mock.calls[0]! as [string, { method: string; body: string; timeoutMs: number }];
    expect(path).toBe("/profiles/p1/home-layout/assistant/rows");
    expect(init.method).toBe("POST");
    expect(JSON.parse(init.body)).toEqual({ rows: [{ title: "90s Sci-Fi", description: "Films", rules }] });
    expect(init.timeoutMs).toBe(SMART_LIST_RESOLVE_TIMEOUT_MS);
  });
});

describe("Home folder covers kept by the API (#1647)", () => {
  beforeEach(() => request.mockReset().mockResolvedValue({}));

  it("goes into the folder by an absolute address under the API, for the TV to load", async () => {
    const { folderCoverUrl } = await import("./tv");
    const { runtimeConfig } = await import("./runtime");
    const spy = vi.spyOn(runtimeConfig, "getApiBase");
    spy.mockReturnValue("/api/");
    expect(folderCoverUrl("/images/covers/x.jpg")).toBe(`${window.location.origin}/api/images/covers/x.jpg`);
    spy.mockReturnValue("https://api.example.com");
    expect(folderCoverUrl("/images/covers/x.jpg")).toBe("https://api.example.com/images/covers/x.jpg");
    spy.mockRestore();
  });

  it("waits longer than the server gives the image provider for two images", async () => {
    await tvApi.generateFolderCovers("p1", "Cosy", "POSTER", " ");
    const [path, init] = request.mock.calls[0]! as [string, { body: string; timeoutMs: number }];
    expect(path).toBe("/profiles/p1/collections/cover-images/generate");
    expect(JSON.parse(init.body)).toEqual({ title: "Cosy", shape: "POSTER" });
    expect(init.timeoutMs).toBeGreaterThan(120_000);
  });
});
