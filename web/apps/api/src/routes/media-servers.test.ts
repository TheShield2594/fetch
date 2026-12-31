import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const SERVER_ID = "22222222-2222-4222-8222-222222222222";

const mediaServersMock = {
  getPlexLinkPending: vi.fn(),
  getProfileMediaServer: vi.fn(),
  listProfileMediaServers: vi.fn(),
  MAX_LIBRARIES: 500,
  MEDIA_SERVER_PROVIDERS: ["plex", "jellyfin", "emby"],
  MediaServerError: class MediaServerError extends Error {},
  pollPlexLink: vi.fn(),
  refreshMediaServerLibraries: vi.fn(),
  removeMediaServer: vi.fn(),
  signInMediaBrowser: vi.fn(),
  startPlexLink: vi.fn(),
  syncMediaServer: vi.fn(),
};
vi.mock("../lib/media-servers.js", () => mediaServersMock);
vi.mock("../lib/connections.js", () => ({ changeConnectionDetails: vi.fn() }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
}));

const buildApp = (): Promise<FastifyInstance> => buildRouteApp(() => import("./media-servers.js"));

describe("media server routes: request checks", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mediaServersMock.signInMediaBrowser.mockResolvedValue({ serverName: "Home", userName: "me" });
  });

  it("signs in to Jellyfin with the trimmed address and user name", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/media-servers/jellyfin/sign-in",
      payload: { address: " http://jf.local ", username: " me ", password: "pw" },
    });
    expect(response.statusCode).toBe(201);
    expect(mediaServersMock.signInMediaBrowser).toHaveBeenCalledWith(PROFILE_ID, "jellyfin", {
      address: "http://jf.local",
      username: "me",
      password: "pw",
    });
  });

  it.each([
    ["no body", undefined, "address and username are required"],
    ["a blank user name", { address: "http://jf.local", username: " " }, "address and username are required"],
    ["an address past the length limit", { address: `http://jf.local/${"/".repeat(2_048)}x`, username: "me" }, "address must be at most 2048 characters"],
    ["a numeric address", { address: 5, username: "me" }, "address must be a string"],
  ])("refuses a sign-in with %s", async (_label, payload, error) => {
    const app = await buildApp();
    const url = "/media-servers/emby/sign-in";
    const response = await app.inject(payload ? { method: "POST", url, payload } : { method: "POST", url });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error });
    expect(mediaServersMock.signInMediaBrowser).not.toHaveBeenCalled();
  });

  it.each([
    ["PATCH", "", { importWatchState: true }],
    ["POST", "/libraries/refresh", undefined],
    ["POST", "/sync", undefined],
    ["DELETE", "", undefined],
  ] as const)("refuses a malformed id on %s %s before looking the server up", async (method, suffix, payload) => {
    const app = await buildApp();
    const url = `/media-servers/not-a-uuid${suffix}`;
    const response = await app.inject(payload ? { method, url, payload } : { method, url });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "id must be a valid UUID" });
    expect(mediaServersMock.getProfileMediaServer).not.toHaveBeenCalled();
  });

  it("refuses an importWatchState that isn't a boolean", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "PATCH",
      url: `/media-servers/${SERVER_ID}`,
      payload: { importWatchState: "yes" },
    });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "importWatchState must be a boolean" });
  });

  it("asks for a change when the PATCH body has none", async () => {
    mediaServersMock.getProfileMediaServer.mockResolvedValue({ id: SERVER_ID });
    const app = await buildApp();
    const response = await app.inject({ method: "PATCH", url: `/media-servers/${SERVER_ID}` });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "importWatchState or selectedLibraries is required" });
  });

  it("keeps its own message for a selectedLibraries that isn't a list of ids", async () => {
    mediaServersMock.getProfileMediaServer.mockResolvedValue({ id: SERVER_ID });
    const app = await buildApp();
    const response = await app.inject({
      method: "PATCH",
      url: `/media-servers/${SERVER_ID}`,
      payload: { selectedLibraries: [1, 2] },
    });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "selectedLibraries must be a list of library ids" });
  });
});
