import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyReply, FastifyRequest } from "fastify";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const OTHER_PROFILE_ID = "22222222-2222-4222-8222-222222222222";

const prismaMock = {
  profile: { findUnique: vi.fn(), findMany: vi.fn(), findFirst: vi.fn(), create: vi.fn() },
  helpSession: { findFirst: vi.fn(), update: vi.fn(), updateMany: vi.fn() },
};

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));
vi.mock("./profile-token.js", () => ({ verifyProfileToken: vi.fn(() => false) }));

class FakeReply {
  statusCode?: number;
  body?: unknown;
  code(code: number) {
    this.statusCode = code;
    return this;
  }
  send(payload: unknown) {
    this.body = payload;
    return this;
  }
}

const makeRequest = (profileId?: string, profileToken?: string): FastifyRequest =>
  ({
    headers: {
      ...(profileId ? { "x-profile-id": profileId } : {}),
      ...(profileToken ? { "x-profile-token": profileToken } : {}),
    },
  }) as unknown as FastifyRequest;

const loadProfileLib = async () => import("./profile.js");

describe("resolveProfile caching", () => {
  beforeEach(async () => {
    vi.resetModules();
    vi.clearAllMocks();
    // Each test re-imports the module, but the cache lives in ./cache.js, which
    // vitest also re-instantiates on resetModules — clear it anyway so ordering
    // between tests can never leak a hit.
    const { profileCacheClear } = await import("./cache.js");
    profileCacheClear();
  });

  it("resolves a profile by id and reuses it for later requests", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: null });
    const { resolveProfile } = await loadProfileLib();

    for (let i = 0; i < 5; i++) {
      const request = makeRequest(PROFILE_ID);
      const reply = new FakeReply();
      await resolveProfile(request, reply as unknown as FastifyReply);
      expect(reply.statusCode).toBeUndefined();
      expect(request.profileId).toBe(PROFILE_ID);
    }

    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(1);
  });

  it("collapses a parallel burst into one query, not one per request", async () => {
    // The dashboard's requests all arrive before the first lookup resolves, so a
    // plain read-through cache would let every one of them hit the database.
    let release: (value: { id: string; pinHash: null }) => void = () => {};
    prismaMock.profile.findUnique.mockReturnValue(
      new Promise((resolve) => {
        release = resolve;
      })
    );
    const { resolveProfile } = await loadProfileLib();

    const requests = Array.from({ length: 11 }, () => makeRequest(PROFILE_ID));
    const pending = Promise.all(
      requests.map((request) => resolveProfile(request, new FakeReply() as unknown as FastifyReply))
    );

    release({ id: PROFILE_ID, pinHash: null });
    await pending;

    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(1);
    for (const request of requests) expect(request.profileId).toBe(PROFILE_ID);
  });

  it("caches the single-profile fallback probe as well", async () => {
    prismaMock.profile.findMany.mockResolvedValue([{ id: PROFILE_ID, pinHash: null }]);
    const { resolveProfile } = await loadProfileLib();

    for (let i = 0; i < 3; i++) {
      const request = makeRequest();
      await resolveProfile(request, new FakeReply() as unknown as FastifyReply);
      expect(request.profileId).toBe(PROFILE_ID);
    }

    expect(prismaMock.profile.findMany).toHaveBeenCalledTimes(1);
  });

  it("keeps enforcing the PIN gate on cached profiles", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hashed" });
    const { resolveProfile } = await loadProfileLib();

    for (let i = 0; i < 2; i++) {
      const request = makeRequest(PROFILE_ID);
      const reply = new FakeReply();
      await resolveProfile(request, reply as unknown as FastifyReply);
      expect(reply.statusCode).toBe(401);
      expect(request.profileId).toBeUndefined();
    }

    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(1);
  });

  it("re-reads from the database after the cache is invalidated", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: null });
    const { resolveProfile, invalidateProfileCache } = await loadProfileLib();

    await resolveProfile(makeRequest(PROFILE_ID), new FakeReply() as unknown as FastifyReply);
    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(1);

    // A PIN was added to the profile out of band; the mutation route invalidates.
    invalidateProfileCache();
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hashed" });

    const reply = new FakeReply();
    await resolveProfile(makeRequest(PROFILE_ID), reply as unknown as FastifyReply);

    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(2);
    expect(reply.statusCode).toBe(401);
  });

  it("does not cache unknown profile ids", async () => {
    prismaMock.profile.findUnique.mockResolvedValue(null);
    const { resolveProfile } = await loadProfileLib();

    for (let i = 0; i < 2; i++) {
      const reply = new FakeReply();
      await resolveProfile(makeRequest(OTHER_PROFILE_ID), reply as unknown as FastifyReply);
      expect(reply.statusCode).toBe(404);
    }

    expect(prismaMock.profile.findUnique).toHaveBeenCalledTimes(2);
  });

  it("rejects a malformed profile id without touching the database", async () => {
    const { resolveProfile } = await loadProfileLib();
    const reply = new FakeReply();

    await resolveProfile(makeRequest("not-a-uuid"), reply as unknown as FastifyReply);

    expect(reply.statusCode).toBe(400);
    expect(prismaMock.profile.findUnique).not.toHaveBeenCalled();
  });
});

describe("isProfileLocked", () => {
  beforeEach(async () => {
    vi.resetModules();
    vi.clearAllMocks();
    const { profileCacheClear } = await import("./cache.js");
    profileCacheClear();
    // `clearAllMocks` clears calls but not implementations, so state the
    // starting point rather than depending on the mock factory being
    // re-evaluated — one test below sets this to true.
    const { verifyProfileToken } = await import("./profile-token.js");
    vi.mocked(verifyProfileToken).mockReturnValue(false);
  });

  it("leaves a profile without a PIN open", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: null });
    const { isProfileLocked } = await loadProfileLib();

    expect(await isProfileLocked(makeRequest(), PROFILE_ID)).toBe(false);
  });

  it("locks a PIN-protected profile against a request carrying no profile token", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "scrypt$..." });
    const { isProfileLocked } = await loadProfileLib();

    expect(await isProfileLocked(makeRequest(), PROFILE_ID)).toBe(true);
  });

  it("opens it again for a request whose profile token verifies", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "scrypt$..." });
    const { verifyProfileToken } = await import("./profile-token.js");
    vi.mocked(verifyProfileToken).mockReturnValue(true);
    const { isProfileLocked } = await loadProfileLib();

    const request = makeRequest(PROFILE_ID, "signed-profile-token");
    expect(await isProfileLocked(request, PROFILE_ID)).toBe(false);
    // The token actually off this request, checked against the profile being
    // opened — reading the wrong header, or verifying against some other id,
    // would still have returned false above.
    // A token is only good for the PIN it was minted under, so the stored hash
    // is passed along too.
    expect(verifyProfileToken).toHaveBeenCalledWith("signed-profile-token", PROFILE_ID, "scrypt$...");
  });

  it("treats an unknown profile as unlocked, leaving the 404 to the caller", async () => {
    prismaMock.profile.findUnique.mockResolvedValue(null);
    const { isProfileLocked } = await loadProfileLib();

    expect(await isProfileLocked(makeRequest(), OTHER_PROFILE_ID)).toBe(false);
  });
});

describe("resolveProfileParam", () => {
  beforeEach(async () => {
    vi.resetModules();
    vi.clearAllMocks();
    const { profileCacheClear } = await import("./cache.js");
    profileCacheClear();
  });

  const paramRequest = (id: string) =>
    ({ headers: {}, params: { id } }) as unknown as FastifyRequest;

  it("acts as the profile named in the path, whatever the header says", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: OTHER_PROFILE_ID, pinHash: null });
    const { resolveProfileParam } = await loadProfileLib();
    const request = paramRequest(OTHER_PROFILE_ID);
    (request.headers as Record<string, string>)["x-profile-id"] = PROFILE_ID;
    const reply = new FakeReply();
    await resolveProfileParam(request, reply as unknown as FastifyReply);
    expect(reply.statusCode).toBeUndefined();
    expect(request.profileId).toBe(OTHER_PROFILE_ID);
  });

  it("answers 400 for a malformed id and 404 for an unknown one", async () => {
    const { resolveProfileParam } = await loadProfileLib();
    const bad = new FakeReply();
    await resolveProfileParam(paramRequest("nope"), bad as unknown as FastifyReply);
    expect(bad.statusCode).toBe(400);

    prismaMock.profile.findUnique.mockResolvedValue(null);
    const missing = new FakeReply();
    await resolveProfileParam(paramRequest(PROFILE_ID), missing as unknown as FastifyReply);
    expect(missing.statusCode).toBe(404);
  });

  it("keeps a PIN-locked profile locked without its profile token", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hash" });
    const { resolveProfileParam } = await loadProfileLib();
    const request = paramRequest(PROFILE_ID);
    const reply = new FakeReply();
    await resolveProfileParam(request, reply as unknown as FastifyReply);
    expect(reply.statusCode).toBe(401);
    expect(request.profileId).toBeUndefined();
  });

  describe("Ask a helper", () => {
    const helperRequest = (id: string, method: string) =>
      ({
        headers: {},
        params: { id },
        method,
        auth: { kind: "session", sessionId: "s", accountId: "helper", isAdmin: false },
      }) as unknown as FastifyRequest;

    // Another account's profile, PIN-locked: only an open help session lets the helper in.
    beforeEach(() => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hash", accountId: "owner" });
    });

    it("lets the helper of an open session in, past the PIN, and tells the TV when they change something", async () => {
      prismaMock.helpSession.findFirst.mockResolvedValue({ id: "help" });
      const { resolveProfileParam } = await loadProfileLib();

      const read = helperRequest(PROFILE_ID, "GET");
      const readReply = new FakeReply();
      await resolveProfileParam(read, readReply as unknown as FastifyReply);
      expect(readReply.statusCode).toBeUndefined();
      expect(read.profileId).toBe(PROFILE_ID);
      expect(prismaMock.helpSession.updateMany).not.toHaveBeenCalled();

      const write = helperRequest(PROFILE_ID, "PATCH");
      await resolveProfileParam(write, new FakeReply() as unknown as FastifyReply);
      expect(write.profileId).toBe(PROFILE_ID);
      // Marked changed once the change has been answered (index.ts), not before it is made.
      expect(write.helpChangeSessionId).toBe("help");
      expect(read.helpChangeSessionId).toBeUndefined();
      // A read as much as a write: neither may see an addon's address.
      expect(read.viaHelpGrantOnly).toBe(true);
      expect(write.viaHelpGrantOnly).toBe(true);
      expect(prismaMock.helpSession.updateMany).not.toHaveBeenCalled();
    });

    it("lets a helper signed in to the TV's own account past the PIN too", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hash", accountId: "helper" });
      prismaMock.helpSession.findFirst.mockResolvedValue({ id: "help" });
      const { resolveProfileParam } = await loadProfileLib();
      const request = helperRequest(PROFILE_ID, "PUT");
      const reply = new FakeReply();
      await resolveProfileParam(request, reply as unknown as FastifyReply);
      expect(reply.statusCode).toBeUndefined();
      expect(request.helpChangeSessionId).toBe("help");
      // The PIN wasn't given: only the session let them in.
      expect(request.viaHelpGrantOnly).toBe(true);
    });

    it("doesn't narrow what someone sees of a profile they could open anyway", async () => {
      prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: null, accountId: "helper" });
      prismaMock.helpSession.findFirst.mockResolvedValue({ id: "help" });
      const { resolveProfileParam } = await loadProfileLib();
      const request = helperRequest(PROFILE_ID, "GET");
      await resolveProfileParam(request, new FakeReply() as unknown as FastifyReply);
      expect(request.profileId).toBe(PROFILE_ID);
      expect(request.viaHelpGrantOnly).toBe(false);
    });

    it("keeps everyone else out of another account's profile", async () => {
      prismaMock.helpSession.findFirst.mockResolvedValue(null);
      const { resolveProfileParam } = await loadProfileLib();
      const request = helperRequest(PROFILE_ID, "GET");
      const reply = new FakeReply();
      await resolveProfileParam(request, reply as unknown as FastifyReply);
      expect(reply.statusCode).toBe(404);
      expect(request.profileId).toBeUndefined();
    });
  });
});

describe("resolveProfile for the addon service on a signed install URL", () => {
  const API_TOKEN = "test-api-token";
  let previousToken: string | undefined;

  beforeEach(async () => {
    vi.resetModules();
    vi.clearAllMocks();
    const { profileCacheClear } = await import("./cache.js");
    profileCacheClear();
    previousToken = process.env.API_TOKEN;
    process.env.API_TOKEN = API_TOKEN;
    prismaMock.profile.findUnique.mockResolvedValue({ id: PROFILE_ID, pinHash: "hashed", accountId: null });
  });

  afterEach(() => {
    if (previousToken === undefined) delete process.env.API_TOKEN;
    else process.env.API_TOKEN = previousToken;
  });

  const addonRequest = async (
    profileId: string,
    { serviceToken = true, keyFor }: { serviceToken?: boolean; keyFor?: string | null }
  ): Promise<FastifyRequest> => {
    const { deriveServiceToken, deriveStremioProfileKey, SERVICE_TOKEN_HEADER, STREMIO_PROFILE_KEY_HEADER } =
      await import("@fetch/shared");
    const headers: Record<string, string> = { "x-profile-id": profileId };
    if (serviceToken) headers[SERVICE_TOKEN_HEADER] = deriveServiceToken(API_TOKEN);
    if (keyFor) headers[STREMIO_PROFILE_KEY_HEADER] = deriveStremioProfileKey(API_TOKEN, keyFor);
    return { headers } as unknown as FastifyRequest;
  };

  const resolve = async (request: FastifyRequest) => {
    const { resolveProfile } = await loadProfileLib();
    const reply = new FakeReply();
    await resolveProfile(request, reply as unknown as FastifyReply);
    return reply;
  };

  it("lets the addon act as a PIN-protected profile when it presents that profile's signed key", async () => {
    const request = await addonRequest(PROFILE_ID, { keyFor: PROFILE_ID });
    const reply = await resolve(request);
    expect(reply.statusCode).toBeUndefined();
    expect(request.profileId).toBe(PROFILE_ID);
  });

  it("keeps the PIN for an unsigned addon URL, which carries no key", async () => {
    const request = await addonRequest(PROFILE_ID, { keyFor: null });
    const reply = await resolve(request);
    expect(reply.statusCode).toBe(401);
    expect(request.profileId).toBeUndefined();
  });

  it("refuses the key without the service token, so a key alone is not a profile token", async () => {
    const request = await addonRequest(PROFILE_ID, { serviceToken: false, keyFor: PROFILE_ID });
    const reply = await resolve(request);
    expect(reply.statusCode).toBe(401);
  });

  it("refuses another profile's key", async () => {
    const request = await addonRequest(PROFILE_ID, { keyFor: OTHER_PROFILE_ID });
    const reply = await resolve(request);
    expect(reply.statusCode).toBe(401);
  });

  it("refuses a key derived under a different API token", async () => {
    const { deriveStremioProfileKey, STREMIO_PROFILE_KEY_HEADER } = await import("@fetch/shared");
    const request = await addonRequest(PROFILE_ID, { keyFor: null });
    (request.headers as Record<string, string>)[STREMIO_PROFILE_KEY_HEADER] = deriveStremioProfileKey(
      "some-other-token",
      PROFILE_ID
    );
    const reply = await resolve(request);
    expect(reply.statusCode).toBe(401);
  });
});

describe("loosensParentalLimits", () => {
  const kids = { isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false };

  it("calls lifting any limit a loosening", async () => {
    const { loosensParentalLimits } = await loadProfileLib();
    expect(loosensParentalLimits(kids, { isKidsProfile: false })).toBe(true);
    expect(loosensParentalLimits(kids, { maxRating: "TEENS" })).toBe(true);
    expect(loosensParentalLimits(kids, { maxRating: null })).toBe(true);
    expect(loosensParentalLimits(kids, { allowUnrated: true })).toBe(true);
  });

  it("never calls tightening, or sending the same values back, a loosening", async () => {
    const { loosensParentalLimits } = await loadProfileLib();
    expect(loosensParentalLimits(kids, { ...kids })).toBe(false);
    expect(loosensParentalLimits(kids, { maxRating: "ALL_AGES" })).toBe(false);
    expect(loosensParentalLimits(kids, {})).toBe(false);
    const open = { isKidsProfile: false, maxRating: null, allowUnrated: true };
    expect(loosensParentalLimits(open, { isKidsProfile: true, maxRating: "ADULTS_ONLY", allowUnrated: false })).toBe(false);
    expect(loosensParentalLimits(open, { maxRating: null })).toBe(false);
  });
});
