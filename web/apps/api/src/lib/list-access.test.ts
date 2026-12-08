import { beforeEach, describe, expect, it, vi } from "vitest";

const prismaMock = {
  list: { findFirst: vi.fn() },
  listMember: { findUnique: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const { allows, listAccess, membershipCounts, requireListAccess } = await import("./list-access.js");

const LIST = "22222222-2222-4222-8222-222222222222";
const OWNER = "11111111-1111-4111-8111-111111111111";
const MEMBER = "33333333-3333-4333-8333-333333333333";
const ACCOUNT = "44444444-4444-4444-8444-444444444444";

const adult = { accountId: ACCOUNT, isKidsProfile: false };

const memberRow = (role: "view" | "edit", over: { kind?: string; owner?: object; member?: object } = {}) => ({
  listId: LIST,
  profileId: MEMBER,
  role,
  list: { id: LIST, kind: over.kind ?? "custom", profileId: OWNER, profile: over.owner ?? adult },
  profile: over.member ?? adult,
});

const reply = () => {
  const sent: { code?: number; body?: unknown } = {};
  const r = {
    code: (code: number) => {
      sent.code = code;
      return r;
    },
    send: (body: unknown) => {
      sent.body = body;
      return r;
    },
  };
  return { reply: r as never, sent };
};

describe("allows", () => {
  it("ranks owner over edit over view over none", () => {
    const matrix = (["owner", "edit", "view", "none"] as const).map((access) =>
      (["owner", "edit", "view"] as const).map((needed) => allows(access, needed))
    );
    expect(matrix).toEqual([
      [true, true, true],
      [false, true, true],
      [false, false, true],
      [false, false, false],
    ]);
  });
});

describe("membershipCounts", () => {
  it("needs a custom list, one account and no kids profile on either side", () => {
    expect(membershipCounts({ kind: "custom" }, adult, adult)).toBe(true);
    expect(membershipCounts({ kind: "watchlist" }, adult, adult)).toBe(false);
    expect(membershipCounts({ kind: "smart" }, adult, adult)).toBe(false);
    expect(membershipCounts({ kind: "custom" }, adult, { accountId: "other", isKidsProfile: false })).toBe(false);
    expect(membershipCounts({ kind: "custom" }, { accountId: null, isKidsProfile: false }, { accountId: null, isKidsProfile: false })).toBe(false);
    expect(membershipCounts({ kind: "custom" }, { ...adult, isKidsProfile: true }, adult)).toBe(false);
    expect(membershipCounts({ kind: "custom" }, adult, { ...adult, isKidsProfile: true })).toBe(false);
  });
});

describe("listAccess and requireListAccess", () => {
  beforeEach(() => vi.clearAllMocks());

  it("the owner's list is the owner's, without reading the shares", async () => {
    prismaMock.list.findFirst.mockResolvedValue({ id: LIST, profileId: OWNER });
    expect(await listAccess(LIST, OWNER)).toBe("owner");
    expect(prismaMock.listMember.findUnique).not.toHaveBeenCalled();
  });

  it("answers the role a counting share gives, and none for one that doesn't count", async () => {
    prismaMock.list.findFirst.mockResolvedValue(null);
    prismaMock.listMember.findUnique.mockResolvedValue(memberRow("edit"));
    expect(await listAccess(LIST, MEMBER)).toBe("edit");
    prismaMock.listMember.findUnique.mockResolvedValue(memberRow("view", { member: { ...adult, isKidsProfile: true } }));
    expect(await listAccess(LIST, MEMBER)).toBe("none");
    prismaMock.listMember.findUnique.mockResolvedValue(null);
    expect(await listAccess(LIST, MEMBER)).toBe("none");
  });

  it("404s no access, 403s too little, and hands back the list for enough", async () => {
    prismaMock.list.findFirst.mockResolvedValue(null);

    prismaMock.listMember.findUnique.mockResolvedValue(null);
    let r = reply();
    expect(await requireListAccess(r.reply, LIST, MEMBER, "view")).toBeNull();
    expect(r.sent.code).toBe(404);

    prismaMock.listMember.findUnique.mockResolvedValue(memberRow("view"));
    r = reply();
    expect(await requireListAccess(r.reply, LIST, MEMBER, "edit")).toBeNull();
    expect(r.sent.code).toBe(403);

    prismaMock.listMember.findUnique.mockResolvedValue(memberRow("edit"));
    r = reply();
    expect(await requireListAccess(r.reply, LIST, MEMBER, "owner")).toBeNull();
    expect(r.sent.code).toBe(403);

    r = reply();
    const found = await requireListAccess(r.reply, LIST, MEMBER, "edit");
    expect(found).toEqual({ list: { id: LIST, kind: "custom", profileId: OWNER }, access: "edit" });
    expect(r.sent.code).toBeUndefined();
  });
});
