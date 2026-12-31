import { describe, expect, it, vi } from "vitest";
import type { FastifyPluginAsync } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import type { AuthPrincipal } from "../lib/request-auth.js";

/** A sign-in's code connects whichever account it is typed into, so a read-only token isn't shown one. */

vi.mock("../lib/prisma.js", () => ({ prisma: {} }));
vi.mock("../lib/profile.js", () => ({
  resolveProfile: async (request: { profileId?: string }) => {
    request.profileId = "11111111-1111-4111-8111-111111111111";
  },
}));
const pending = { userCode: "ABCD" };
const status = async () => ({ configured: true, connected: false, pending });
vi.mock("../lib/simkl.js", async (original) => ({ ...(await original<object>()), getSimklStatus: status }));
vi.mock("../lib/mdblist.js", async (original) => ({ ...(await original<object>()), getMdbListStatus: status }));
vi.mock("../lib/media-servers.js", async (original) => ({
  ...(await original<object>()),
  listProfileMediaServers: async () => [],
  getPlexLinkPending: async () => pending,
}));

const ROUTES: [string, string, () => Promise<{ default: FastifyPluginAsync }>][] = [
  ["/simkl/status", "pending", () => import("./simkl.js")],
  ["/mdblist/status", "pending", () => import("./mdblist.js")],
  ["/media-servers", "plexLink", () => import("./media-servers.js")],
];

describe.each(ROUTES)("GET %s", (url, field, load) => {
  it("leaves a pending sign-in's code out for a read-only token only", async () => {
    const seenBy = async (auth: AuthPrincipal) => {
      const app = await buildRouteApp(load, {}, auth);
      return (await app.inject({ method: "GET", url })).json<Record<string, unknown>>()[field];
    };
    expect(await seenBy({ kind: "pat", tokenId: "t", accountId: "a", readOnly: true })).toBeNull();
    expect(await seenBy({ kind: "pat", tokenId: "t", accountId: "a", readOnly: false })).toEqual(pending);
  });
});
