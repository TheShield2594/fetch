import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyRequest } from "fastify";

// The pool's own client: a lookup made here, rather than on the transaction
// handed in, is a second connection the account import would wait on.
const globalPrisma = {
  account: { findFirst: vi.fn() },
  profile: { count: vi.fn(), create: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: globalPrisma }));

const { createProfileForRequest } = await import("./profile-create.js");

const ADMIN_ID = "99999999-9999-4999-8999-999999999999";

/** The operator's `API_TOKEN`, which acts for the admin's account. */
const operator = { auth: { kind: "token" }, headers: {} } as unknown as FastifyRequest;

describe("createProfileForRequest", () => {
  beforeEach(() => vi.clearAllMocks());

  it("finds the admin account through the transaction it was given", async () => {
    const tx = {
      account: { findFirst: vi.fn(async () => ({ id: ADMIN_ID })) },
      profile: {
        count: vi.fn(),
        create: vi.fn(async ({ data }: { data: { name: string; accountId: string } }) => ({ id: "p", ...data })),
      },
    };

    const made = await createProfileForRequest(operator, { name: "Robin" }, tx as never);

    expect(made.ok).toBe(true);
    expect(tx.account.findFirst).toHaveBeenCalledTimes(1);
    expect(globalPrisma.account.findFirst).not.toHaveBeenCalled();
    expect(tx.profile.create).toHaveBeenCalledWith(
      expect.objectContaining({ data: expect.objectContaining({ name: "Robin", accountId: ADMIN_ID }) })
    );
  });

  it("still uses the pool's client when no transaction is given", async () => {
    globalPrisma.account.findFirst.mockResolvedValue({ id: ADMIN_ID });
    globalPrisma.profile.create.mockImplementation(async ({ data }: { data: object }) => ({ id: "p", ...data }));

    const made = await createProfileForRequest(operator, { name: "Robin" });

    expect(made.ok).toBe(true);
    expect(globalPrisma.account.findFirst).toHaveBeenCalledTimes(1);
  });
});
