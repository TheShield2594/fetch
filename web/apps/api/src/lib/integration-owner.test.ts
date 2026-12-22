import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyRequest } from "fastify";
import type { AuthPrincipal } from "./request-auth.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

const prismaMock = {
  profile: { findUnique: vi.fn() },
  account: { findUnique: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));
vi.mock("./sessions.js", () => ({ findAdminAccountId: async () => "admin-account" }));

const request = (auth: AuthPrincipal | undefined, headers: Record<string, string> = {}, profileId?: string) =>
  ({ auth, headers, ...(profileId ? { profileId } : {}) }) as unknown as FastifyRequest;

describe("ownerForRequest", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "friend-account" });
  });

  it("is the signed-in account, whatever profile is named", async () => {
    const { ownerForRequest } = await import("./integration-owner.js");
    const session: AuthPrincipal = { kind: "session", sessionId: "s", accountId: "own-account", isAdmin: false };
    expect(await ownerForRequest(request(session, { "x-profile-id": PROFILE_ID }))).toBe("own-account");
    expect(prismaMock.profile.findUnique).not.toHaveBeenCalled();
  });

  // The Stremio addon calls with API_TOKEN for every install URL it serves.
  it("is the named profile's account for API_TOKEN", async () => {
    const { ownerForRequest } = await import("./integration-owner.js");
    expect(await ownerForRequest(request({ kind: "token" }, { "x-profile-id": PROFILE_ID }))).toBe("friend-account");
    expect(await ownerForRequest(request({ kind: "token" }, {}, PROFILE_ID))).toBe("friend-account");
  });

  it("falls back to the admin for API_TOKEN naming no profile, or one that doesn't exist", async () => {
    const { ownerForRequest } = await import("./integration-owner.js");
    expect(await ownerForRequest(request({ kind: "token" }))).toBe("admin-account");
    expect(await ownerForRequest(request({ kind: "token" }, { "x-profile-id": "not-a-uuid" }))).toBe("admin-account");
    prismaMock.profile.findUnique.mockResolvedValue(null);
    expect(await ownerForRequest(request({ kind: "token" }, { "x-profile-id": PROFILE_ID }))).toBe("admin-account");
  });

  it("does not let an unauthenticated request pick an account by header", async () => {
    const { ownerForRequest } = await import("./integration-owner.js");
    expect(await ownerForRequest(request(undefined, { "x-profile-id": PROFILE_ID }))).toBe("admin-account");
  });
});

describe("outboundScopeForRequest", () => {
  const ADMINS = new Set(["admin-account"]);
  const scopeFor = async (profileAccount: string, caller: string, viaHelpGrantOnly: boolean) => {
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: profileAccount });
    prismaMock.account.findUnique.mockImplementation(async ({ where }: { where: { id: string } }) => ({ isAdmin: ADMINS.has(where.id) }));
    const { outboundScopeForRequest } = await import("./integration-owner.js");
    const auth: AuthPrincipal = { kind: "session", sessionId: "s", accountId: caller, isAdmin: ADMINS.has(caller) };
    const scope = await outboundScopeForRequest(Object.assign(request(auth), { viaHelpGrantOnly }), PROFILE_ID);
    return scope.allowPrivateNetwork;
  };

  it("lets the admin's own request reach the private network", async () => {
    expect(await scopeFor("admin-account", "admin-account", false)).toBe(true);
  });

  it("doesn't lend a helper the admin's reach", async () => {
    expect(await scopeFor("admin-account", "friend-account", true)).toBe(false);
  });

  it("doesn't lend a friend's profile the reach of an admin helping it", async () => {
    expect(await scopeFor("friend-account", "admin-account", true)).toBe(false);
  });

  it("keeps the admin's reach when they help a profile of their own", async () => {
    expect(await scopeFor("admin-account", "admin-account", true)).toBe(true);
  });
});
