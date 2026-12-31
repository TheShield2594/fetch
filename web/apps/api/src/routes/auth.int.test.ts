import { beforeAll, describe, expect, it } from "vitest";
import type { FastifyInstance, InjectOptions } from "fastify";
import { deriveServiceToken, SERVICE_TOKEN_HEADER } from "@fetch/shared";
import { prisma } from "../lib/prisma.js";
import { buildIntApp, createProfile } from "../lib/test-fixtures/int-db.js";

// Accounts end to end, through the real auth gate: the first-run admin, invites,
// sign-in, and — the point of all of it — that one account can neither see nor
// touch another's profiles, while install-wide settings stay with the admin.

const API_TOKEN = "int-test-api-token";
process.env.API_TOKEN = API_TOKEN;
const WEBHOOK_SECRET = "int-test-webhook-secret";
process.env.WEBHOOK_SECRET = WEBHOOK_SECRET;

/** What the add-on service sends with `FETCH_ADDON_KEY`: its service token, and no bearer. */
const ADDON_HEADERS = { [SERVICE_TOKEN_HEADER]: deriveServiceToken(API_TOKEN) };

let app: FastifyInstance;

beforeAll(async () => {
  const [{ registerAuthGate }, auth, profiles, lists, settings, devices, syncOverview, profileAddons, webhookKey, jellyfin, trakt, ai, notifications] =
    await Promise.all([
      import("../lib/auth-gate.js"),
      import("./auth.js"),
      import("./profiles.js"),
      import("./lists.js"),
      import("./settings.js"),
      import("./devices.js"),
      import("./sync-overview.js"),
      import("./profile-addons.js"),
      import("./webhook-key.js"),
      import("./webhooks/jellyfin.js"),
      import("./trakt.js"),
      import("./ai.js"),
      import("./notifications.js"),
    ]);
  app = await buildIntApp(async (instance) => {
    registerAuthGate(instance);
    await instance.register(auth.default);
    await instance.register(profiles.default);
    await instance.register(lists.default);
    await instance.register(settings.default);
    await instance.register(devices.default);
    await instance.register(syncOverview.default);
    await instance.register(profileAddons.default);
    await instance.register(webhookKey.default);
    await instance.register(jellyfin.default);
    await instance.register(trakt.default);
    await instance.register(ai.default);
    await instance.register(notifications.default);
  });
});

const call = (bearer: string | null, options: InjectOptions) =>
  app.inject({
    ...options,
    headers: { ...(bearer ? { authorization: `Bearer ${bearer}` } : {}), ...options.headers },
  });

const bootstrapAdmin = async () => {
  const response = await call(API_TOKEN, {
    method: "POST",
    url: "/auth/bootstrap",
    payload: { username: "Owner", password: "owner-password" },
  });
  expect(response.statusCode).toBe(201);
  return response.json();
};

const inviteFriend = async (adminToken: string) => {
  const created = await call(adminToken, { method: "POST", url: "/auth/invites", payload: {} });
  expect(created.statusCode).toBe(201);
  const { invite } = created.json();
  const registered = await call(null, {
    method: "POST",
    url: "/auth/register",
    payload: { inviteCode: invite.code, username: "friend", password: "friend-password" },
  });
  expect(registered.statusCode).toBe(201);
  return { code: invite.code, ...(registered.json()) };
};

const profilesOf = async (token: string) =>
  (await call(token, { method: "GET", url: "/profiles" })).json().profiles as { id: string; name: string }[];

describe("first-run setup", () => {
  it("reports setup as required until the admin exists", async () => {
    expect((await call(null, { method: "GET", url: "/auth/status" })).json()).toEqual({ setupRequired: true, sso: null });
    await bootstrapAdmin();
    expect((await call(null, { method: "GET", url: "/auth/status" })).json()).toEqual({ setupRequired: false, sso: null });
  });

  it("tells only API_TOKEN whether a second account exists", async () => {
    const { token } = await bootstrapAdmin();
    expect((await call(API_TOKEN, { method: "GET", url: "/auth/status" })).json()).toEqual({
      setupRequired: false,
      multipleAccounts: false,
      sso: null,
    });

    await inviteFriend(token);
    expect((await call(API_TOKEN, { method: "GET", url: "/auth/status" })).json()).toEqual({
      setupRequired: false,
      multipleAccounts: true,
      sso: null,
    });
    expect((await call(null, { method: "GET", url: "/auth/status" })).json()).toEqual({ setupRequired: false, sso: null });
    expect((await call(token, { method: "GET", url: "/auth/status" })).json()).toEqual({ setupRequired: false, sso: null });
    // The add-on service asks with its own key now, not API_TOKEN (#637).
    expect(
      (await call(null, { method: "GET", url: "/auth/status", headers: ADDON_HEADERS })).json()
    ).toEqual({ setupRequired: false, multipleAccounts: true, sso: null });
  });

  it("makes the admin with API_TOKEN, lowercases the name and hands over existing profiles", async () => {
    const legacy = await createProfile("Living room");
    const { account } = await bootstrapAdmin();

    expect(account).toMatchObject({ username: "owner", isAdmin: true });
    expect((await prisma.profile.findUniqueOrThrow({ where: { id: legacy.id } })).accountId).toBe(account.id);
  });

  it("refuses to run twice, and refuses anything but API_TOKEN", async () => {
    const { token } = await bootstrapAdmin();

    const again = await call(API_TOKEN, {
      method: "POST",
      url: "/auth/bootstrap",
      payload: { username: "second", password: "second-password" },
    });
    expect(again.statusCode).toBe(409);

    const withSession = await call(token, {
      method: "POST",
      url: "/auth/bootstrap",
      payload: { username: "second", password: "second-password" },
    });
    expect(withSession.statusCode).toBe(403);

    const anonymous = await call(null, { method: "POST", url: "/auth/bootstrap", payload: {} });
    expect(anonymous.statusCode).toBe(401);
  });
});

describe("sign-in", () => {
  it("signs in with the right password, refuses the wrong one the same way as an unknown name", async () => {
    await bootstrapAdmin();

    const wrong = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "owner", password: "nope-nope-nope" },
    });
    const unknown = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "nobody", password: "owner-password" },
    });
    expect(wrong.statusCode).toBe(401);
    expect(unknown.statusCode).toBe(401);
    expect(wrong.json()).toEqual(unknown.json());

    const right = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "OWNER", password: "owner-password" },
    });
    expect(right.statusCode).toBe(200);
    const me = await call(right.json().token, { method: "GET", url: "/auth/me" });
    expect(me.json()).toMatchObject({ account: { username: "owner", isAdmin: true }, isAdmin: true });
  });

  it("locks the account after repeated wrong passwords", async () => {
    await bootstrapAdmin();
    for (let attempt = 0; attempt < 5; attempt += 1) {
      await call(null, { method: "POST", url: "/auth/login", payload: { username: "owner", password: "wrong-wrong" } });
    }
    const locked = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "owner", password: "owner-password" },
    });
    expect(locked.statusCode).toBe(429);
  });

  it("locks only the address that guessed, so one client can't keep the owner out", async () => {
    await bootstrapAdmin();
    const attacker = { remoteAddress: "203.0.113.7" };
    for (let attempt = 0; attempt < 5; attempt += 1) {
      await call(null, {
        method: "POST",
        url: "/auth/login",
        payload: { username: "owner", password: "wrong-wrong" },
        ...attacker,
      });
    }
    const blocked = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "owner", password: "owner-password" },
      ...attacker,
    });
    expect(blocked.statusCode).toBe(429);

    const owner = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "owner", password: "owner-password" },
      remoteAddress: "198.51.100.20",
    });
    expect(owner.statusCode).toBe(200);
  });

  it("locks an unknown username exactly as it locks a real one", async () => {
    await bootstrapAdmin();
    for (let attempt = 0; attempt < 5; attempt += 1) {
      await call(null, { method: "POST", url: "/auth/login", payload: { username: "nobody", password: "wrong-wrong" } });
    }
    const locked = await call(null, {
      method: "POST",
      url: "/auth/login",
      payload: { username: "nobody", password: "wrong-wrong" },
    });
    expect(locked.statusCode).toBe(429);
  });

  it("ends the session on sign-out", async () => {
    const { token } = await bootstrapAdmin();
    expect((await call(token, { method: "POST", url: "/auth/logout" })).statusCode).toBe(204);
    expect((await call(token, { method: "GET", url: "/auth/me" })).statusCode).toBe(401);
  });

  it("signs other devices out when the password changes", async () => {
    const { token: first } = await bootstrapAdmin();
    const second = (
      await call(null, { method: "POST", url: "/auth/login", payload: { username: "owner", password: "owner-password" } })
    ).json().token as string;

    const changed = await call(first, {
      method: "POST",
      url: "/auth/password",
      payload: { currentPassword: "owner-password", newPassword: "a-new-password" },
    });
    expect(changed.statusCode).toBe(204);
    expect((await call(first, { method: "GET", url: "/auth/me" })).statusCode).toBe(200);
    expect((await call(second, { method: "GET", url: "/auth/me" })).statusCode).toBe(401);
  });

  // #1146: the same rule as the temporary-password screen.
  it("refuses a new password that is the current one, and signs nobody out for it", async () => {
    const { token: first } = await bootstrapAdmin();
    const second = (
      await call(null, { method: "POST", url: "/auth/login", payload: { username: "owner", password: "owner-password" } })
    ).json().token as string;

    const unchanged = await call(first, {
      method: "POST",
      url: "/auth/password",
      payload: { currentPassword: "owner-password", newPassword: "owner-password" },
    });
    expect(unchanged.statusCode).toBe(400);
    expect(unchanged.json().code).toBe("password_unchanged");
    expect((await call(second, { method: "GET", url: "/auth/me" })).statusCode).toBe(200);
  });
});

describe("invites", () => {
  it("gives the invited person an account with a profile of their own", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);

    const friendProfiles = await profilesOf(friend.token);
    expect(friendProfiles).toEqual([expect.objectContaining({ name: "friend" })]);
    const me = await call(friend.token, { method: "GET", url: "/auth/me" });
    expect(me.json()).toMatchObject({ account: { username: "friend", isAdmin: false }, isAdmin: false });
  });

  it("works once", async () => {
    const admin = await bootstrapAdmin();
    const { code } = await inviteFriend(admin.token);

    const reused = await call(null, {
      method: "POST",
      url: "/auth/register",
      payload: { inviteCode: code, username: "someone", password: "someone-password" },
    });
    expect(reused.statusCode).toBe(400);
    expect(reused.json().code).toBe("invite_invalid");
  });

  // #1140: the invite page asks before its form is filled in.
  it("says whether a link can still be used, and why not", async () => {
    const admin = await bootstrapAdmin();
    const created = await call(admin.token, { method: "POST", url: "/auth/invites", payload: {} });
    const { code } = created.json().invite as { code: string };
    const check = (inviteCode: string) => call(null, { method: "POST", url: "/auth/invite/check", payload: { inviteCode } });

    const fresh = await check(code);
    expect(fresh.statusCode).toBe(200);
    expect(fresh.json()).toMatchObject({ valid: true });
    expect((await check("not-a-real-code")).json()).toEqual({ valid: false, reason: "unknown" });

    await call(null, {
      method: "POST",
      url: "/auth/register",
      payload: { inviteCode: code, username: "friend", password: "friend-password" },
    });
    expect((await check(code)).json()).toEqual({ valid: false, reason: "used" });

    const second = await call(admin.token, { method: "POST", url: "/auth/invites", payload: {} });
    const revoked = second.json().invite as { code: string; id: string };
    await call(admin.token, { method: "DELETE", url: `/auth/invites/${revoked.id}` });
    expect((await check(revoked.code)).json()).toEqual({ valid: false, reason: "unknown" });

    const third = await call(admin.token, { method: "POST", url: "/auth/invites", payload: {} });
    const lapsed = third.json().invite as { code: string; id: string };
    await prisma.invite.update({ where: { id: lapsed.id }, data: { expiresAt: new Date(Date.now() - 1000) } });
    expect((await check(lapsed.code)).json()).toEqual({ valid: false, reason: "expired" });
  });

  it("can only be made by the admin", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);

    const attempt = await call(friend.token, { method: "POST", url: "/auth/invites", payload: {} });
    expect(attempt.statusCode).toBe(403);
  });

  it("refuses a name that is taken, and leaves the invite usable", async () => {
    const admin = await bootstrapAdmin();
    const created = await call(admin.token, { method: "POST", url: "/auth/invites", payload: {} });
    const code = created.json().invite.code as string;

    const taken = await call(null, {
      method: "POST",
      url: "/auth/register",
      payload: { inviteCode: code, username: "owner", password: "another-password" },
    });
    expect(taken.statusCode).toBe(409);

    const retry = await call(null, {
      method: "POST",
      url: "/auth/register",
      payload: { inviteCode: code, username: "friend", password: "friend-password" },
    });
    expect(retry.statusCode).toBe(201);
  });
});

describe("one account's data is invisible to another", () => {
  it("lists only your own profiles", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner's profile" } });
    const friend = await inviteFriend(admin.token);

    expect((await profilesOf(admin.token)).map((p) => p.name)).toEqual(["Owner's profile"]);
    expect((await profilesOf(friend.token)).map((p) => p.name)).toEqual(["friend"]);
    // API_TOKEN is the operator, and sees the whole install.
    expect(await profilesOf(API_TOKEN)).toHaveLength(2);
  });

  it("answers another account's profile as if it didn't exist", async () => {
    const admin = await bootstrapAdmin();
    const ownerProfile = (
      await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner's profile" } })
    ).json().profile as { id: string };
    const friend = await inviteFriend(admin.token);

    const lists = await call(friend.token, {
      method: "GET",
      url: "/lists",
      headers: { "x-profile-id": ownerProfile.id },
    });
    expect(lists.statusCode).toBe(404);

    const rename = await call(friend.token, {
      method: "PATCH",
      url: `/profiles/${ownerProfile.id}`,
      payload: { name: "mine now" },
    });
    expect(rename.statusCode).toBe(404);

    const remove = await call(friend.token, { method: "DELETE", url: `/profiles/${ownerProfile.id}`, payload: {} });
    expect(remove.statusCode).toBe(404);
    expect(await prisma.profile.findUnique({ where: { id: ownerProfile.id } })).not.toBeNull();
  });

  it("picks your only profile when no profile header is sent", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner's profile" } });
    const friend = await inviteFriend(admin.token);

    const created = await call(friend.token, {
      method: "POST",
      url: "/lists",
      payload: { name: "Friend's picks", kind: "custom" },
    });
    expect(created.statusCode).toBe(201);
    const list = await prisma.list.findFirstOrThrow({ where: { name: "Friend's picks" }, include: { profile: true } });
    expect(list.profile.accountId).toBe(friend.account.id);
  });
});

describe("install-wide settings", () => {
  it("are read by everyone and changed only by the admin", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);

    expect((await call(friend.token, { method: "GET", url: "/settings/preferences" })).statusCode).toBe(200);

    const friendWrite = await call(friend.token, {
      method: "POST",
      url: "/settings/preferences",
      payload: { language: "fr-FR" },
    });
    expect(friendWrite.statusCode).toBe(403);
    expect(friendWrite.json().code).toBe("admin_required");

    const adminWrite = await call(admin.token, {
      method: "POST",
      url: "/settings/preferences",
      payload: { language: "fr-FR" },
    });
    expect(adminWrite.statusCode).toBe(200);
  });
});

describe("removing an account", () => {
  it("takes its profiles and their data with it, and can't remove the admin", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);

    expect(
      (await call(admin.token, { method: "DELETE", url: `/auth/accounts/${admin.account.id}` })).statusCode
    ).toBe(400);

    const removed = await call(admin.token, {
      method: "DELETE",
      url: `/auth/accounts/${friend.account.id}`,
      payload: { adminPassword: "owner-password" },
    });
    expect(removed.statusCode).toBe(204);
    expect(await prisma.profile.count({ where: { accountId: friend.account.id } })).toBe(0);
    expect((await call(friend.token, { method: "GET", url: "/auth/me" })).statusCode).toBe(401);
  });
});

/** The password `bootstrapAdmin` or `inviteFriend` gave the account signed in with this token. */
const passwordFor = async (token: string) =>
  `${(await call(token, { method: "GET", url: "/auth/me" })).json().account.username}-password`;

/** Pairs a TV the way the TV and the website do, confirmed by `confirmer`. */
const pairTv = async (confirmer: string, name = "Living room") => {
  const started = await call(null, { method: "POST", url: "/devices/pair/start", payload: { name } });
  expect(started.statusCode).toBe(201);
  const { code, pollSecret } = started.json() as { code: string; pollSecret: string };
  const payload = { code, currentPassword: await passwordFor(confirmer) };
  expect((await call(confirmer, { method: "POST", url: "/devices/pair/confirm", payload })).statusCode).toBe(200);
  const polled = await call(null, {
    method: "GET",
    url: "/devices/pair/poll",
    headers: { "x-pairing-secret": pollSecret },
  });
  expect(polled.statusCode).toBe(200);
  return polled.json() as { token: string; device: { id: string } };
};

describe("a paired TV belongs to the account that paired it", () => {
  it("sees that account's profiles and nobody else's", async () => {
    const admin = await bootstrapAdmin();
    const ownerProfile = (
      await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner's profile" } })
    ).json().profile as { id: string };
    const friend = await inviteFriend(admin.token);
    const tv = await pairTv(friend.token);

    expect((await profilesOf(tv.token)).map((p) => p.name)).toEqual(["friend"]);
    const slotted = (await call(tv.token, { method: "GET", url: "/devices/me/profiles" })).json().profiles as {
      name: string;
    }[];
    expect(slotted.map((p) => p.name)).toEqual(["friend"]);

    const ownerAddons = await call(tv.token, { method: "GET", url: `/profiles/${ownerProfile.id}/addons` });
    expect(ownerAddons.statusCode).toBe(404);
  });

  it("is listed and managed only by its own account", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const friendsTv = await pairTv(friend.token, "Friend's TV");
    await pairTv(admin.token, "Owner's TV");

    const namesFor = async (token: string) =>
      ((await call(token, { method: "GET", url: "/devices" })).json().devices as { name: string }[]).map((d) => d.name);
    expect(await namesFor(admin.token)).toEqual(["Owner's TV"]);
    expect(await namesFor(friend.token)).toEqual(["Friend's TV"]);

    const revoke = await call(admin.token, { method: "DELETE", url: `/devices/${friendsTv.device.id}` });
    expect(revoke.statusCode).toBe(404);
    expect((await call(friendsTv.token, { method: "GET", url: "/devices/me" })).statusCode).toBe(200);
  });

  it("goes to the admin when it was paired before accounts existed", async () => {
    const legacy = await prisma.device.create({ data: { name: "Old TV", tokenHash: "legacy-hash" } });
    const { account } = await bootstrapAdmin();

    expect((await prisma.device.findUniqueOrThrow({ where: { id: legacy.id } })).accountId).toBe(account.id);
  });

  it("can't change the server's settings", async () => {
    const admin = await bootstrapAdmin();
    const tv = await pairTv(admin.token);

    const write = await call(tv.token, { method: "POST", url: "/settings/preferences", payload: { language: "it-IT" } });
    expect(write.statusCode).toBe(403);
  });
});

describe("the sync overview", () => {
  it("shows an account its own profiles and TVs, and the install's jobs only to the admin", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner's profile" } });
    await pairTv(admin.token, "Owner's TV");
    const friend = await inviteFriend(admin.token);

    const overview = (await call(friend.token, { method: "GET", url: "/sync/overview" })).json() as {
      profiles: { name: string }[];
      devices: unknown[];
      server: { jobs: unknown[] };
    };
    expect(overview.profiles.map((p) => p.name)).toEqual(["friend"]);
    expect(overview.devices).toEqual([]);
    expect(overview.server.jobs).toEqual([]);
  });
});

const jellyfinStop = (credential: string, query = "", user = "") =>
  call(null, {
    method: "POST",
    url: `/webhooks/jellyfin?token=${encodeURIComponent(credential)}${query}`,
    payload: { NotificationType: "PlaybackStop", ItemType: "Movie", Name: "The Matrix", Provider_imdb: "tt0133093", NotificationUsername: user },
  });

const watchedProfiles = async () =>
  (await prisma.watchEvent.findMany({ select: { profileId: true } })).map((event) => event.profileId);

describe("media-server webhooks", () => {
  it("record an account's key's plays in that account's profile", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const [friendProfile] = await profilesOf(friend.token);

    const made = await call(friend.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "friend-password" } });
    expect(made.statusCode).toBe(201);
    const { key } = made.json() as { key: string };
    expect(key).toMatch(/^fwh_/);
    expect((await call(friend.token, { method: "GET", url: "/auth/webhook-key" })).json()).toMatchObject({ configured: true });

    expect((await jellyfinStop(key)).statusCode).toBe(201);
    expect(await watchedProfiles()).toEqual([friendProfile!.id]);
  });

  it("can't reach another account's profile, by ID or by name", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Sam" } });
    const [adminProfile] = await profilesOf(admin.token);
    const friend = await inviteFriend(admin.token);
    const [friendProfile] = await profilesOf(friend.token);
    const { key } = (await call(friend.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "friend-password" } })).json() as { key: string };

    expect((await jellyfinStop(key, `&profile=${adminProfile!.id}`)).statusCode).toBe(404);
    expect((await jellyfinStop(WEBHOOK_SECRET, `&profile=${friendProfile!.id}`)).statusCode).toBe(404);
    expect(await watchedProfiles()).toEqual([]);

    // The friend's Jellyfin user shares a name with the admin's profile; the
    // play still stays in the friend's account.
    expect((await jellyfinStop(key, "", adminProfile!.name)).statusCode).toBe(201);
    // And WEBHOOK_SECRET with the friend's name stays with the admin.
    expect((await jellyfinStop(WEBHOOK_SECRET, "", friendProfile!.name)).statusCode).toBe(201);
    expect((await watchedProfiles()).sort()).toEqual([friendProfile!.id, adminProfile!.id].sort());
    expect(await prisma.watchEvent.count({ where: { profileId: friendProfile!.id } })).toBe(1);
  });

  it("take the account's password to make, and the wrong one shows in its activity", async () => {
    const admin = await bootstrapAdmin();
    const make = (payload?: object) => call(admin.token, { method: "POST", url: "/auth/webhook-key", ...(payload ? { payload } : {}) });
    expect((await make()).json().code).toBe("password_required");
    expect((await make({ currentPassword: "wrong" })).statusCode).toBe(401);
    expect((await call(admin.token, { method: "GET", url: "/auth/webhook-key" })).json().configured).toBe(false);
    type Activity = { events: { id: string; kind: string }[]; more: boolean };
    const activity = (await call(admin.token, { method: "GET", url: "/auth/activity" })).json<Activity>();
    expect(activity.events[0]!.kind).toBe("password_check_failed");
    expect(activity.more).toBe(false);
    // The page after the newest event starts with the one before it.
    const older = (await call(admin.token, { method: "GET", url: `/auth/activity?before=${activity.events[0]!.id}` })).json<Activity>();
    expect(older.events.map((event) => event.id)).toEqual(activity.events.slice(1).map((event) => event.id));
  });

  it("stop working once the key is replaced or removed", async () => {
    const admin = await bootstrapAdmin();
    const { key: first } = (await call(admin.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "owner-password" } })).json() as { key: string };
    const { key: second } = (await call(admin.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "owner-password" } })).json() as { key: string };

    expect((await jellyfinStop(first)).statusCode).toBe(403);
    expect((await jellyfinStop(second)).statusCode).toBe(201);

    expect((await call(admin.token, { method: "DELETE", url: "/auth/webhook-key" })).statusCode).toBe(204);
    expect((await jellyfinStop(second)).statusCode).toBe(403);
    expect((await call(admin.token, { method: "GET", url: "/auth/webhook-key" })).json()).toEqual({ configured: false, createdAt: null, lastUsedAt: null });
  });

  it("note when a media server last got through with the key, and forget it with the key", async () => {
    const admin = await bootstrapAdmin();
    const { key } = (await call(admin.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "owner-password" } })).json() as { key: string };
    const status = async () => (await call(admin.token, { method: "GET", url: "/auth/webhook-key" })).json() as { lastUsedAt: string | null };

    expect((await status()).lastUsedAt).toBeNull();
    expect((await jellyfinStop(key)).statusCode).toBe(201);
    const first = (await status()).lastUsedAt;
    expect(first).not.toBeNull();

    // Within the minute: no second write.
    await jellyfinStop(key);
    expect((await status()).lastUsedAt).toBe(first);

    // A new key starts with nothing received.
    await call(admin.token, { method: "POST", url: "/auth/webhook-key", payload: { currentPassword: "owner-password" } });
    expect((await status()).lastUsedAt).toBeNull();
  });

  it("keys are managed only by a signed-in account", async () => {
    expect((await call(API_TOKEN, { method: "POST", url: "/auth/webhook-key" })).statusCode).toBe(400);
    expect((await call(null, { method: "POST", url: "/auth/webhook-key" })).statusCode).toBe(401);
  });
});

const seedTrakt = (profileId: string) =>
  prisma.traktToken.create({
    data: { id: profileId, profileId, accessToken: "a", refreshToken: "r", expiresAt: new Date(Date.now() + 86_400_000) },
  });

describe("Trakt connections", () => {
  it("are each profile's own, even within one account", async () => {
    process.env.TRAKT_CLIENT_ID = "id";
    const admin = await bootstrapAdmin();
    const first = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Me" } })).json().profile as { id: string };
    const second = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Kid" } })).json().profile as { id: string };
    const friend = await inviteFriend(admin.token);
    await seedTrakt(first.id);

    const status = async (token: string, profileId?: string) =>
      (
        await call(token, {
          method: "GET",
          url: "/trakt/status",
          ...(profileId ? { headers: { "x-profile-id": profileId } } : {}),
        })
      ).json() as { connected: boolean };
    expect(await status(admin.token, first.id)).toMatchObject({ connected: true });
    expect(await status(admin.token, second.id)).toMatchObject({ connected: false });
    expect(await status(friend.token)).toMatchObject({ connected: false });

    // The other profile disconnecting its (absent) Trakt leaves this one's alone.
    const disconnect = await call(admin.token, { method: "POST", url: "/trakt/disconnect", headers: { "x-profile-id": second.id } });
    expect(disconnect.statusCode).toBe(200);
    expect(await prisma.traktToken.count({ where: { id: first.id } })).toBe(1);
  });

  it("go with their profile when it is deleted", async () => {
    const admin = await bootstrapAdmin();
    const keep = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Keep" } })).json().profile as { id: string };
    const gone = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Gone" } })).json().profile as { id: string };
    await seedTrakt(keep.id);
    await seedTrakt(gone.id);
    const { saveConnection } = await import("../lib/connections.js");
    await saveConnection({ profileId: gone.id, provider: "simkl", credentials: { accessToken: "t" }, details: {} });
    await saveConnection({ profileId: keep.id, provider: "plex", externalKey: "srv|1", credentials: { token: "t" }, details: {} });
    await prisma.kV.create({ data: { key: `trakt:lastPolledAt:${gone.id}`, value: "x", updatedAt: new Date() } });

    const deleted = await call(admin.token, { method: "DELETE", url: `/profiles/${gone.id}`, headers: { "x-profile-id": keep.id } });
    expect(deleted.statusCode).toBe(204);

    expect((await prisma.traktToken.findMany()).map((row) => row.id)).toEqual([keep.id]);
    expect((await prisma.profileConnection.findMany()).map((row) => row.profileId)).toEqual([keep.id]);
    expect(await prisma.kV.count({ where: { key: { endsWith: gone.id } } })).toBe(0);
  });

  it("go with an account when it is removed", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner" } });
    const [adminProfile] = await profilesOf(admin.token);
    const friend = await inviteFriend(admin.token);
    const [friendProfile] = await profilesOf(friend.token);
    await seedTrakt(adminProfile!.id);
    await seedTrakt(friendProfile!.id);
    await prisma.kV.create({ data: { key: `trakt:lastPolledAt:${friendProfile!.id}`, value: "x", updatedAt: new Date() } });

    expect((await call(admin.token, {
      method: "DELETE",
      url: `/auth/accounts/${friend.account.id}`,
      payload: { adminPassword: "owner-password" },
    })).statusCode).toBe(204);

    expect((await prisma.traktToken.findMany()).map((row) => row.id)).toEqual([adminProfile!.id]);
    expect(await prisma.kV.count({ where: { key: { endsWith: friendProfile!.id } } })).toBe(0);
  });
});

const aiConfig = (url: string) => ({
  config: { url, headers: { Authorization: "Bearer sk-test" }, payload: { model: "test-model" } },
});

describe("AI, preferences and notifications", () => {
  it("give each account its own AI provider, on the LAN for the admin only", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);

    const lan = await call(friend.token, { method: "POST", url: "/ai/config", payload: aiConfig("http://192.168.1.20:11434/v1/chat/completions") });
    expect(lan.statusCode).toBe(400);

    const pub = await call(friend.token, { method: "POST", url: "/ai/config", payload: aiConfig("https://api.example.com/v1/chat/completions") });
    expect(pub.statusCode).toBe(200);
    expect((await call(friend.token, { method: "GET", url: "/ai/config" })).json()).toMatchObject({ configured: true });
    expect((await call(admin.token, { method: "GET", url: "/ai/config" })).json()).toMatchObject({ configured: false });

    const adminLan = await call(admin.token, { method: "POST", url: "/ai/config", payload: aiConfig("http://192.168.1.20:11434/v1/chat/completions") });
    expect(adminLan.statusCode).toBe(200);
  });

  it("keep a friend's notification channels off the LAN", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Owner" } });
    const friend = await inviteFriend(admin.token);
    const channel = (url: string) => ({ kind: "webhook", name: "Hook", url });

    expect((await call(friend.token, { method: "POST", url: "/notifications/channels", payload: channel("http://10.0.0.5/hook") })).statusCode).toBe(400);
    expect((await call(friend.token, { method: "POST", url: "/notifications/channels", payload: channel("https://hooks.example.com/x") })).statusCode).toBe(201);
    expect((await call(admin.token, { method: "POST", url: "/notifications/channels", payload: channel("http://10.0.0.5/hook") })).statusCode).toBe(201);
  });

  it("keep region and spoiler protection per account, and the language with the admin", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const prefs = async (token: string) =>
      (await call(token, { method: "GET", url: "/settings/preferences" })).json() as { region: string; language: string; spoilerProtection: boolean };

    expect((await call(friend.token, { method: "POST", url: "/settings/preferences", payload: { region: "GB", spoilerProtection: true } })).statusCode).toBe(200);
    expect(await prefs(friend.token)).toMatchObject({ region: "GB", spoilerProtection: true });
    expect(await prefs(admin.token)).toMatchObject({ region: "US", spoilerProtection: false });

    expect((await call(friend.token, { method: "POST", url: "/settings/preferences", payload: { language: "de-DE" } })).statusCode).toBe(403);
    expect((await call(admin.token, { method: "POST", url: "/settings/preferences", payload: { language: "de-DE" } })).statusCode).toBe(200);
    expect(await prefs(friend.token)).toMatchObject({ language: "de-DE" });
  });

  it("hand the install's AI provider to the admin, still readable", async () => {
    const { writeSecretKv } = await import("../lib/secret-store.js");
    await writeSecretKv("ai:config", JSON.stringify(aiConfig("http://127.0.0.1:11434/v1").config));

    const admin = await bootstrapAdmin();

    expect((await call(admin.token, { method: "GET", url: "/ai/config" })).json()).toMatchObject({ configured: true });
    expect(await prisma.kV.findUnique({ where: { key: "ai:config" } })).toBeNull();
  });
});

// #637: the add-on holds a key derived from API_TOKEN instead of the token, and
// the API lets that key do what the add-on does and nothing more.
describe("the add-on service's own key", () => {
  it("reads any account's profile for the install URL it serves, and changes nothing", async () => {
    const { token } = await bootstrapAdmin();
    const friend = await inviteFriend(token);
    const [friendProfile] = await profilesOf(friend.token);
    const asFriend = { ...ADDON_HEADERS, "x-profile-id": friendProfile!.id };

    const profiles = await call(null, { method: "GET", url: "/profiles", headers: ADDON_HEADERS });
    expect(profiles.statusCode).toBe(200);
    expect(profiles.json().profiles.map((p: { id: string }) => p.id)).toContain(friendProfile!.id);
    expect((await call(null, { method: "GET", url: "/lists", headers: asFriend })).statusCode).toBe(200);
    expect((await call(null, { method: "GET", url: "/settings/preferences", headers: asFriend })).statusCode).toBe(200);

    const refused = [
      { method: "POST", url: "/lists", payload: { name: "Mine now" } },
      { method: "POST", url: "/profiles", payload: { name: "Intruder" } },
      { method: "DELETE", url: `/profiles/${friendProfile!.id}` },
      { method: "POST", url: "/settings/preferences", payload: { spoilerProtection: true } },
      { method: "POST", url: "/auth/invites", payload: {} },
      { method: "GET", url: "/auth/accounts" },
    ] as const;
    for (const request of refused) {
      const response = await call(null, { ...request, headers: asFriend });
      expect(response.statusCode, `${request.method} ${request.url}`).toBe(403);
    }
    expect(await profilesOf(friend.token)).toHaveLength(1);
  });
});

// A slot is a TV's place for a profile, and the website can give it to another profile while
// the TV is off. The TV names the profile it means, so its push can't land on another (#1521).
describe("a TV's push names the profile it means in the slot", () => {
  type Slotted = { slot: number; id: string; name: string };
  const slotsOf = async (token: string) =>
    (await call(token, { method: "GET", url: "/devices/me/profiles" })).json().profiles as Slotted[];
  const pushSlot = (tv: { token: string }, slot: number, actingId: string, payload: Record<string, unknown>) =>
    call(tv.token, { method: "PUT", url: `/devices/me/profiles/${slot}`, headers: { "x-profile-id": actingId }, payload });

  /** An admin with a TV that knows "Kid" in slot 2, then Kid deleted and "Guest" created on the website. */
  const kidReplacedByGuest = async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Main" } });
    const kid = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Kid" } })).json().profile as { id: string };
    const tv = await pairTv(admin.token);
    const before = await slotsOf(tv.token);
    expect(before.find((p) => p.slot === 2)?.id).toBe(kid.id);
    const main = before.find((p) => p.slot === 1)!;

    expect((await call(admin.token, { method: "DELETE", url: `/profiles/${kid.id}` })).statusCode).toBe(204);
    const guest = (await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Guest" } })).json().profile as { id: string };
    expect((await slotsOf(tv.token)).find((p) => p.slot === 2)?.id).toBe(guest.id);
    return { admin, tv, kid, guest, main };
  };

  it("refuses an edit of a profile that has left the slot, leaving the one there now alone", async () => {
    const { tv, kid, guest, main } = await kidReplacedByGuest();

    const stale = await pushSlot(tv, 2, main.id, { name: "Kiddo", expectedProfileId: kid.id });

    expect(stale.statusCode).toBe(409);
    expect(stale.json().code).toBe("slot_changed");
    expect((await prisma.profile.findUniqueOrThrow({ where: { id: guest.id } })).name).toBe("Guest");
    expect(await prisma.profile.count({ where: { id: kid.id } })).toBe(0);
  });

  it("adds a profile made on the TV beside the one the website put in its slot", async () => {
    const { tv, guest, main } = await kidReplacedByGuest();

    const made = await pushSlot(tv, 2, main.id, { name: "Grandma", expectedProfileId: null });

    expect(made.statusCode).toBe(201);
    expect(made.json().profile).toMatchObject({ slot: 2, name: "Grandma" });
    expect((await prisma.profile.findUniqueOrThrow({ where: { id: guest.id } })).name).toBe("Guest");
    const slots = await slotsOf(tv.token);
    expect(slots.find((p) => p.slot === 2)?.name).toBe("Grandma");
    expect(slots.find((p) => p.id === guest.id)?.slot).toBe(3);
  });

  it("takes a retried create whose answer was lost as the same profile", async () => {
    const admin = await bootstrapAdmin();
    await call(admin.token, { method: "POST", url: "/profiles", payload: { name: "Main" } });
    const tv = await pairTv(admin.token);
    const main = (await slotsOf(tv.token)).find((p) => p.slot === 1)!;

    const first = await pushSlot(tv, 2, main.id, { name: "Grandma", expectedProfileId: null });
    const retry = await pushSlot(tv, 2, main.id, { name: "Grandma", expectedProfileId: null });

    expect(first.statusCode).toBe(201);
    expect(retry.statusCode).toBe(200);
    expect(retry.json().profile.id).toBe(first.json().profile.id);
    expect((await slotsOf(tv.token)).map((p) => p.name)).toEqual(["Main", "Grandma"]);
  });

  it("answers a TV that doesn't name the profile as it always has", async () => {
    const { tv, guest, main } = await kidReplacedByGuest();

    const renamed = await pushSlot(tv, 2, main.id, { name: "Kiddo" });

    expect(renamed.statusCode).toBe(200);
    expect(renamed.json().profile.id).toBe(guest.id);
  });
});
