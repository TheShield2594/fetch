import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyRequest } from "fastify";

const prismaMock = {
  helpSession: { findFirst: vi.fn(), findMany: vi.fn(), update: vi.fn(), updateMany: vi.fn(), deleteMany: vi.fn() },
  profile: { findUnique: vi.fn(), findFirst: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const {
  findAddonsProfileId,
  findHelpGrant,
  formatHelpCode,
  generateHelpCode,
  hashHelpCode,
  isOpen,
  markHelpChangedReliably,
  normalizeHelpCode,
  parseHelpReport,
  sweepOldHelpSessions,
  MAX_HELP_REPORT_BYTES,
} = await import("./help-session.js");

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";

describe("help codes", () => {
  it("are six characters a person can read aloud", () => {
    for (let i = 0; i < 50; i++) expect(generateHelpCode()).toMatch(/^[A-HJKMNP-TV-Z2-9]{6}$/);
  });

  it("read the same however they are typed", () => {
    expect(normalizeHelpCode(" abc-def ")).toBe("ABCDEF");
    expect(hashHelpCode("abc def")).toBe(hashHelpCode("ABC-DEF"));
    expect(formatHelpCode("ABCDEF")).toBe("ABC-DEF");
  });
});

describe("isOpen", () => {
  const now = new Date("2026-12-09T12:00:00Z");
  it("is open until stopped or past its hour", () => {
    expect(isOpen({ endedAt: null, expiresAt: new Date("2026-12-09T12:30:00Z") }, now)).toBe(true);
    expect(isOpen({ endedAt: now, expiresAt: new Date("2026-12-09T12:30:00Z") }, now)).toBe(false);
    expect(isOpen({ endedAt: null, expiresAt: now }, now)).toBe(false);
  });
});

describe("sweepOldHelpSessions", () => {
  it("deletes sessions, and their reports, a day past their hour", async () => {
    prismaMock.helpSession.deleteMany.mockResolvedValue({ count: 2 });

    expect(await sweepOldHelpSessions(new Date("2026-12-09T12:00:00Z"))).toBe(2);
    expect(prismaMock.helpSession.deleteMany).toHaveBeenCalledWith({
      where: { expiresAt: { lte: new Date("2026-12-08T12:00:00Z") } },
    });
  });
});

describe("parseHelpReport", () => {
  it("keeps the rows and addons, and drops anything else", () => {
    const report = parseHelpReport({
      rows: [
        {
          key: "clock",
          tone: "good",
          title: "The clock is right",
          detail: "",
          extra: "<b>x</b>",
        },
      ],
      addons: [
        {
          name: "Cinemeta",
          enabled: true,
          status: "ok",
          url: "https://secret",
        },
      ],
      appVersion: "2.0.0",
      somethingElse: true,
    });
    expect(report).toEqual({
      rows: [{ key: "clock", tone: "good", title: "The clock is right", detail: "" }],
      addons: [{ name: "Cinemeta", enabled: true, status: "ok" }],
      appVersion: "2.0.0",
    });
  });

  it("refuses what isn't a report", () => {
    expect(parseHelpReport(null)).toBeNull();
    expect(parseHelpReport([])).toBeNull();
    expect(parseHelpReport({ rows: "no" })).toBeNull();
    expect(parseHelpReport({ rows: [{ key: "a", tone: "purple", title: "t" }] })).toBeNull();
    expect(
      parseHelpReport({
        rows: [],
        addons: [{ name: "a", enabled: "yes", status: "ok" }],
      }),
    ).toBeNull();
    expect(
      parseHelpReport({
        rows: [{ key: "a", tone: "good", title: "x".repeat(MAX_HELP_REPORT_BYTES) }],
      }),
    ).toBeNull();
  });
});

describe("findHelpGrant", () => {
  beforeEach(() => vi.clearAllMocks());

  const request = (auth: unknown) => ({ auth }) as FastifyRequest;

  it("looks for an open session this signed-in account joined, for that profile", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue({ id: "s" });
    const now = new Date("2026-12-09T12:00:00Z");

    const grant = await findHelpGrant(
      request({
        kind: "session",
        sessionId: "x",
        accountId: "helper",
        isAdmin: false,
      }),
      PROFILE_ID,
      now,
    );

    expect(grant).toEqual({ id: "s" });
    expect(prismaMock.helpSession.findFirst).toHaveBeenCalledWith({
      where: {
        profileId: PROFILE_ID,
        helperAccountId: "helper",
        endedAt: null,
        expiresAt: { gt: now },
      },
      select: { id: true },
    });
  });

  it("never lets a TV, an access token or API_TOKEN in this way", async () => {
    for (const auth of [
      { kind: "token" },
      { kind: "device", deviceId: "d", accountId: "a" },
      { kind: "pat", tokenId: "t", accountId: "a", readOnly: false },
      undefined,
    ]) {
      expect(await findHelpGrant(request(auth), PROFILE_ID)).toBeNull();
    }
    expect(prismaMock.helpSession.findFirst).not.toHaveBeenCalled();
  });

  const MAIN_ID = "22222222-2222-4222-8222-222222222222";
  const helper = {
    kind: "session",
    sessionId: "x",
    accountId: "helper",
    isAdmin: false,
  };
  const onRoute = (url: string) => ({ auth: helper, routeOptions: { url } }) as unknown as FastifyRequest;

  it("lets the helper change the main profile's addons when the helped profile uses them", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(null);
    prismaMock.helpSession.findMany.mockResolvedValue([{ id: "s", profileId: PROFILE_ID }]);
    prismaMock.profile.findUnique.mockResolvedValue({
      accountId: "relative",
      usesPrimaryAddons: true,
    });
    prismaMock.profile.findFirst.mockResolvedValue({ id: MAIN_ID });
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "relative", usesPrimaryAddons: true, pinHash: null });

    expect(await findHelpGrant(onRoute("/profiles/:id/addons/:addonId"), MAIN_ID)).toEqual({ id: "s" });
    expect(await findHelpGrant(onRoute("/profiles/:id/addons"), MAIN_ID)).toEqual({ id: "s" });
  });

  it("doesn't let the helper past the main profile's own PIN", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(null);
    prismaMock.helpSession.findMany.mockResolvedValue([{ id: "s", profileId: PROFILE_ID }]);
    prismaMock.profile.findFirst.mockResolvedValue({ id: MAIN_ID });
    prismaMock.profile.findUnique.mockResolvedValue({ accountId: "relative", usesPrimaryAddons: true, pinHash: "scrypt$x" });

    expect(await findHelpGrant(onRoute("/profiles/:id/addons"), MAIN_ID)).toBeNull();
  });

  it("gives nothing else of the main profile", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(null);
    prismaMock.helpSession.findMany.mockResolvedValue([{ id: "s", profileId: PROFILE_ID }]);

    expect(await findHelpGrant(onRoute("/profiles/:id/settings"), MAIN_ID)).toBeNull();
    expect(await findHelpGrant(onRoute("/profiles/:id"), MAIN_ID)).toBeNull();
    expect(prismaMock.helpSession.findMany).not.toHaveBeenCalled();
  });

  it("gives no other profile's addons", async () => {
    prismaMock.helpSession.findFirst.mockResolvedValue(null);
    prismaMock.helpSession.findMany.mockResolvedValue([{ id: "s", profileId: PROFILE_ID }]);
    prismaMock.profile.findUnique.mockResolvedValue({
      accountId: "relative",
      usesPrimaryAddons: true,
    });
    prismaMock.profile.findFirst.mockResolvedValue({ id: MAIN_ID });

    expect(await findHelpGrant(onRoute("/profiles/:id/addons"), "33333333-3333-4333-8333-333333333333")).toBeNull();
  });
});

describe("findAddonsProfileId", () => {
  beforeEach(() => vi.clearAllMocks());

  it("is the profile itself unless it uses the main profile's addons", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({
      accountId: "a",
      usesPrimaryAddons: false,
    });
    expect(await findAddonsProfileId(PROFILE_ID)).toBe(PROFILE_ID);
    expect(prismaMock.profile.findFirst).not.toHaveBeenCalled();
  });

  it("is the account's oldest profile when it does", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({
      accountId: "a",
      usesPrimaryAddons: true,
    });
    prismaMock.profile.findFirst.mockResolvedValue({ id: "main" });
    expect(await findAddonsProfileId(PROFILE_ID)).toBe("main");
    expect(prismaMock.profile.findFirst).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { accountId: "a" },
        orderBy: [{ createdAt: "asc" }, { id: "asc" }],
      }),
    );
  });
});

describe("markHelpChangedReliably", () => {
  beforeEach(() => {
    prismaMock.helpSession.updateMany.mockReset();
  });
  const noWait = async () => {};

  it("tries a passing failure again, so the TV still hears of a saved change", async () => {
    prismaMock.helpSession.updateMany.mockRejectedValueOnce(new Error("db busy")).mockResolvedValue({ count: 1 });
    await markHelpChangedReliably("help", noWait);
    expect(prismaMock.helpSession.updateMany).toHaveBeenCalledTimes(2);
    expect(prismaMock.helpSession.updateMany).toHaveBeenLastCalledWith({
      where: { id: "help" },
      data: { changedAt: expect.any(Date) },
    });
  });

  it("gives up after its last try with the error", async () => {
    prismaMock.helpSession.updateMany.mockRejectedValue(new Error("db down"));
    await expect(markHelpChangedReliably("help", noWait)).rejects.toThrow("db down");
    expect(prismaMock.helpSession.updateMany).toHaveBeenCalledTimes(3);
  });
});
