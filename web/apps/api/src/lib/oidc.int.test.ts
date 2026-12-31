import { describe, expect, it } from "vitest";
import { prisma } from "./prisma.js";
import "./test-fixtures/int-db.js";
import { accountForIdentity, linkedIdentity, linkIdentity, unlinkIdentity } from "./oidc.js";
import { createSession } from "./sessions.js";

// "One identity per account, one account per identity" and "deleting the
// account deletes the link" are the migration's unique indexes and foreign key,
// which a mocked Prisma would never notice missing.

const createAccount = (username: string) => prisma.account.create({ data: { username, passwordHash: "x" } });
/** Links as a browser signed in to the account would. */
const link = async (accountId: string, claims: ReturnType<typeof identity>) => {
  const session = await createSession({ id: accountId, passwordHash: "x" });
  return linkIdentity({ accountId, sessionId: session!.sessionId }, claims);
};
const identity = (subject: string) => ({ issuer: "https://id.example", subject, label: subject });

describe("single sign-on identities", () => {
  it("links one identity per account, replacing the one before", async () => {
    const alex = await createAccount("alex");

    expect(await link(alex.id, identity("one"))).toEqual({ ok: true });
    expect(await link(alex.id, identity("two"))).toEqual({ ok: true });

    expect(await accountForIdentity(identity("one"))).toBeNull();
    expect(await accountForIdentity(identity("two"))).toBe(alex.id);
    expect(await prisma.oidcIdentity.count()).toBe(1);
  });

  it("won't give one identity to two accounts", async () => {
    const alex = await createAccount("alex");
    const sam = await createAccount("sam");
    await link(alex.id, identity("one"));

    expect(await link(sam.id, identity("one"))).toEqual({ ok: false, reason: "taken" });
    expect(await accountForIdentity(identity("one"))).toBe(alex.id);
  });

  it("keeps the same subject at another issuer apart", async () => {
    const alex = await createAccount("alex");
    await link(alex.id, identity("one"));

    expect(await accountForIdentity({ ...identity("one"), issuer: "https://other.example" })).toBeNull();
  });

  it("notes the sign-in, and goes with an unlink or the account", async () => {
    const alex = await createAccount("alex");
    await link(alex.id, identity("one"));
    await accountForIdentity(identity("one"));
    expect((await linkedIdentity(alex.id))?.lastUsedAt).not.toBeNull();

    expect(await unlinkIdentity(alex.id)).toBe(true);
    expect(await linkedIdentity(alex.id)).toBeNull();

    await link(alex.id, identity("one"));
    await prisma.account.delete({ where: { id: alex.id } });
    expect(await prisma.oidcIdentity.count()).toBe(0);
  });
});
