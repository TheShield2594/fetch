import { beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { FastifyInstance, InjectOptions } from "fastify";
import { hashPin } from "../lib/pin-hash.js";
import { prisma } from "../lib/prisma.js";
import { rememberClientMetadata } from "../lib/metadata.js";
import { hashSecret } from "../lib/request-auth.js";
import { createSession } from "../lib/sessions.js";
import { buildMetasFromIds } from "../lib/stremio-helpers.js";
import { importTrackerItems } from "../lib/tracker-import.js";
import { buildIntApp } from "../lib/test-fixtures/int-db.js";

// Addresses that work without signing in, against the real schema: what stops
// them, and who may be given one. And the names every account shares.

const API_TOKEN = "int-test-api-token";
process.env.API_TOKEN = API_TOKEN;

let app: FastifyInstance;

beforeAll(async () => {
  const [{ registerAuthGate }, ...routes] = await Promise.all([
    import("../lib/auth-gate.js"),
    import("./auth.js"),
    import("./access-tokens.js"),
    import("./profiles.js"),
    import("./lists.js"),
    import("./shared-lists.js"),
    import("./calendar-feed.js"),
    import("./stremio.js"),
    import("./webhook-key.js"),
  ]);
  app = await buildIntApp(async (instance) => {
    registerAuthGate(instance);
    for (const route of routes) await instance.register(route.default);
  });
});

const call = (bearer: string | null, options: InjectOptions) =>
  app.inject({ ...options, headers: { ...(bearer ? { authorization: `Bearer ${bearer}` } : {}), ...options.headers } });
const status = async (bearer: string | null, method: "GET" | "POST" | "PATCH", url: string, payload?: object) =>
  (await call(bearer, { method, url, ...(payload ? { payload } : {}) })).statusCode;

const PASSWORD = "first-password";

/** An account with one profile and one of every address that works without signing in, each checked to work. */
const makeAccount = async (username: string, isAdmin = false) => {
  const account = await prisma.account.create({ data: { username, passwordHash: await hashPin(PASSWORD), isAdmin } });
  const profile = await prisma.profile.create({ data: { name: username, accountId: account.id } });
  const signIn = async () =>
    (await createSession(await prisma.account.findUniqueOrThrow({ where: { id: account.id } })))!.token;
  const token = await signIn();

  const list = await prisma.list.create({ data: { name: "Weekend", kind: "custom", profileId: profile.id } });
  const feed = (await call(token, { method: "POST", url: "/calendar/feed" })).json().path as string;
  const shared = (await call(token, { method: "POST", url: `/lists/${list.id}/share` })).json().sharePath as string;
  const addon = (await call(token, { method: "GET", url: "/addon/config" })).json().stremioManifestPath as string;
  expect((await call(token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: PASSWORD } })).statusCode).toBeLessThan(300);
  await prisma.setupShare.create({
    data: { codeHash: `c-${username}`, code: "x", accountId: account.id, profileId: profile.id, label: "x", snapshot: "x", addonCount: 0, hasSettings: false, expiresAt: new Date(Date.now() + 60_000) },
  });
  const inviteCode = `invite-${username}`;
  await prisma.invite.create({ data: { codeHash: hashSecret(inviteCode), expiresAt: new Date(Date.now() + 60_000), createdById: account.id } });

  const open = async () => ({
    feed: (await status(null, "GET", feed)) === 200,
    shared: (await status(null, "GET", shared)) === 200,
    addon: (await status(null, "GET", addon)) === 200,
    webhook: (await prisma.account.findUniqueOrThrow({ where: { id: account.id } })).webhookKeyHash !== null,
    setup: (await prisma.setupShare.count({ where: { accountId: account.id, revokedAt: null } })) === 1,
    invites: (await prisma.invite.count({ where: { createdById: account.id, usedAt: null } })) === 1,
  });
  expect(await open()).toEqual(ALL);
  return { account, profile, list, token, signIn, open, inviteCode, feed, addon };
};

const ALL = { feed: true, shared: true, addon: true, webhook: true, setup: true, invites: true };
const NONE = { feed: false, shared: false, addon: false, webhook: false, setup: false, invites: false };

describe("addresses that work without signing in", () => {
  it("stop with a password reset, and another account's don't", async () => {
    const [member, other] = [await makeAccount("member"), await makeAccount("other")];
    const reset = await call(API_TOKEN, { method: "POST", url: `/auth/accounts/${member.account.id}/password`, payload: { newPassword: "temporary-password" } });
    expect(reset.statusCode).toBe(204);
    expect(await member.open()).toEqual(NONE);
    expect(await other.open()).toEqual(ALL);
  });

  it("stop with a password change or a sign-out everywhere only when asked", async () => {
    const { token, open, signIn } = await makeAccount("member");
    const change = (currentPassword: string, newPassword: string, more: object = {}) =>
      status(token, "POST", "/auth/password", { currentPassword, newPassword, ...more });
    expect(await change(PASSWORD, "second-password")).toBe(204);
    expect(await status(token, "POST", "/auth/sessions/revoke-others", {})).toBe(200);
    expect(await open()).toEqual(ALL);
    expect(await change("second-password", "third-password", { replaceLinks: true })).toBe(204);
    expect(await open()).toEqual(NONE);

    const again = await signIn();
    expect(await status(again, "POST", "/auth/webhook-key", { currentPassword: "third-password" })).toBeLessThan(300);
    expect(await status(again, "POST", "/auth/sessions/revoke-others", { replaceLinks: true })).toBe(200);
    expect(await open()).toEqual(NONE);
  });

  it("never come back when turned on again", async () => {
    const { token, open, feed } = await makeAccount("member");
    await status(token, "POST", "/auth/sessions/revoke-others", { replaceLinks: true });
    const fresh = (await call(token, { method: "POST", url: "/calendar/feed" })).json().path as string;
    expect(fresh).not.toBe(feed);
    expect(await status(null, "GET", fresh)).toBe(200);
    expect(await open()).toEqual(NONE);
  });

  it("don't read past a PIN set or changed after they were made", async () => {
    const { token, profile, open, addon } = await makeAccount("member");
    const url = `/profiles/${profile.id}`;
    const patch = (payload: object) => call(token, { method: "PATCH", url, payload });

    expect((await patch({ name: "Renamed" })).statusCode).toBe(200);
    expect(await open()).toEqual(ALL);
    expect((await patch({ pin: "1234" })).statusCode).toBe(200);
    expect(await open()).toEqual({ ...ALL, feed: false, addon: false });
    // A list's owner shares it on purpose, PIN or not.
    const other = await prisma.profile.create({ data: { name: "Other", accountId: profile.accountId } });
    const generation = async (id: string) => (await prisma.profile.findUniqueOrThrow({ where: { id } })).stremioKeyGeneration;
    expect(await generation(profile.id)).toBe(1);
    expect((await patch({ pin: "4321", currentPin: "1234" })).statusCode).toBe(200);
    expect(await generation(profile.id)).toBe(2);
    expect((await patch({ pin: null, currentPin: "4321" })).statusCode).toBe(200);
    expect(await generation(profile.id)).toBe(2);
    expect(await generation(other.id)).toBe(0);
    expect(await status(null, "GET", addon)).toBe(404);
  });

  it("aren't given to an access token, a TV or the addon service, which they would outlive", async () => {
    const { token, account, profile, list } = await makeAccount("member");
    const pat = (await call(token, { method: "POST", url: "/auth/tokens", payload: { name: "Script", currentPassword: PASSWORD } })).json().token as string;
    const tv = "fdt_int-test-tv";
    await prisma.device.create({ data: { name: "TV", accountId: account.id, tokenHash: hashSecret(tv) } });

    for (const bearer of [pat, tv]) {
      const feed = await call(bearer, { method: "GET", url: "/calendar/feed" });
      expect(feed.json()).toEqual({ enabled: true, path: null });
      const config = (await call(bearer, { method: "GET", url: "/addon/config" })).json();
      expect(config).toMatchObject({ stremioManifestPath: null, stremioManifestUrl: null, stremioProfileKey: null });
      expect(config.config.enabledCatalogs).toBeInstanceOf(Array);
      const lists = (await call(bearer, { method: "GET", url: "/lists" })).json().lists as { id: string; sharePath: unknown }[];
      expect(lists.find((row) => row.id === list.id)!.sharePath).toBeNull();
      for (const url of ["/calendar/feed", `/lists/${list.id}/share`, `/profiles/${profile.id}/addon-url/rotate`]) {
        expect(await status(bearer, "POST", url)).toBe(403);
      }
    }
    // The person signed in still sees theirs.
    const own = (await call(token, { method: "GET", url: "/lists" })).json().lists as { id: string; sharePath: unknown }[];
    expect(own.find((row) => row.id === list.id)!.sharePath).toEqual(expect.any(String));
  });
});

describe("an admin's invites", () => {
  const register = async (inviteCode: string, username: string) =>
    status(null, "POST", "/auth/register", { inviteCode, username, password: "new-password" });

  it("end when the role is handed on or the account goes", async () => {
    const [admin, member] = [await makeAccount("admin", true), await makeAccount("member")];
    expect(await status(API_TOKEN, "POST", `/auth/accounts/${member.account.id}/make-admin`)).toBe(204);
    expect((await admin.open()).invites).toBe(false);
    expect(await register(admin.inviteCode, "someone")).toBe(400);
    expect(await register(member.inviteCode, "someone")).toBe(201);

    await prisma.invite.create({ data: { codeHash: hashSecret("left"), expiresAt: new Date(Date.now() + 60_000), createdById: admin.account.id } });
    // Left over from before the role moved: known, but no longer good.
    expect((await call(null, { method: "POST", url: "/auth/invite/check", payload: { inviteCode: "left" } })).json().valid).toBe(false);
    expect(await register("left", "another")).toBe(400);
    expect((await call(API_TOKEN, { method: "DELETE", url: `/auth/accounts/${admin.account.id}` })).statusCode).toBeLessThan(300);
    expect(await prisma.invite.count({ where: { codeHash: hashSecret("left") } })).toBe(0);
  });
});

describe("names every account shares", () => {
  beforeEach(async () => {
    await prisma.item.deleteMany();
    await prisma.metadata.deleteMany();
  });

  it("aren't replaced by a list add or a tracker, only filled in", async () => {
    const { token, list, profile } = await makeAccount("member");
    await prisma.item.createMany({
      data: [
        { type: "movie", imdbId: "tt1", title: "The Matrix" },
        { type: "movie", imdbId: "tt2", title: "Alien" },
        { type: "movie", imdbId: "tt3" },
        { type: "movie", imdbId: "tt5", title: "Heat" },
      ],
    });
    const add = (items: object[]) => status(token, "POST", `/lists/${list.id}/items/add`, { items });
    expect(await status(token, "POST", `/lists/${list.id}/items`, { type: "movie", imdbId: "tt1", title: "Renamed" })).toBe(201);
    expect(
      await add([
        { type: "movie", imdbId: "tt2", title: "Renamed" },
        { type: "movie", imdbId: "tt3", title: "  Aliens " },
        { type: "movie", imdbId: "tt4", title: "x".repeat(5_000) },
      ])
    ).toBeLessThan(300);
    await importTrackerItems(profile.id, [], [{ type: "movie", imdbId: "tt5", title: "Renamed" }]);

    const titles = Object.fromEntries((await prisma.item.findMany()).map((item) => [item.imdbId, item.title]));
    expect(titles).toEqual({ tt1: "The Matrix", tt2: "Alien", tt3: "Aliens", tt4: "x".repeat(300), tt5: "Heat" });
  });

  it("keep an anime title's first name and poster, filling in a missing poster", async () => {
    const send = (name: string, poster?: string) => rememberClientMetadata("kitsu:1", "series", { name, poster });
    const stored = () => prisma.metadata.findFirstOrThrow({ where: { imdbId: "kitsu:1" }, select: { name: true, poster: true } });
    const poster = "https://media.kitsu.app/anime/1/poster.jpg";
    await send("Cowboy Bebop");
    await send("Renamed", poster);
    expect(await stored()).toEqual({ name: "Cowboy Bebop", poster });
    await send("Renamed", "https://media.kitsu.app/anime/2/poster.jpg");
    expect(await stored()).toEqual({ name: "Cowboy Bebop", poster });
  });

  it("come from TMDB in the Stremio catalog once it knows the title", async () => {
    await prisma.item.create({ data: { type: "movie", imdbId: "tt1", title: "Renamed" } });
    await prisma.metadata.create({ data: { imdbId: "tt1", type: "movie", name: "The Matrix" } });
    expect((await buildMetasFromIds(["tt1"], "movie"))[0]!.name).toBe("The Matrix");
  });
});
