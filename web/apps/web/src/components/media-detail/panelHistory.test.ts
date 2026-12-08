import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getWatchHistory: vi.fn() } };
});

const { api } = await import("../../api");
const { fetchPanelHistory } = await import("./panelHistory");
const getWatchHistory = vi.mocked(api.getWatchHistory);

beforeEach(() => {
  getWatchHistory.mockReset();
  getWatchHistory.mockResolvedValue([]);
});

describe("fetchPanelHistory (#1305)", () => {
  it("asks for one page when nothing is shown yet", async () => {
    await fetchPanelHistory("tt1");
    expect(getWatchHistory).toHaveBeenCalledWith(50, 0, { imdbId: "tt1", signal: undefined });
  });

  it("reloads at least as many rows as are on screen, in whole pages", async () => {
    await fetchPanelHistory("tt1", 62);
    expect(getWatchHistory).toHaveBeenCalledWith(100, 0, expect.objectContaining({ imdbId: "tt1" }));
  });

  it("stays inside the API's per-request cap", async () => {
    await fetchPanelHistory("tt1", 480);
    expect(getWatchHistory).toHaveBeenCalledWith(200, 0, expect.objectContaining({ imdbId: "tt1" }));
  });

  it("reports more only when the answer filled what it asked for", async () => {
    getWatchHistory.mockResolvedValue(new Array(100).fill({ id: "x" }) as never);
    expect((await fetchPanelHistory("tt1", 62)).hasMore).toBe(true);
    getWatchHistory.mockResolvedValue(new Array(99).fill({ id: "x" }) as never);
    expect((await fetchPanelHistory("tt1", 62)).hasMore).toBe(false);
  });
});
