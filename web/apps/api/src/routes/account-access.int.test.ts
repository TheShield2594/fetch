import { beforeAll, describe, expect, it } from "vitest";
import type { FastifyInstance, InjectOptions } from "fastify";
import { beginAttempt, releaseAttempt, type StartedAttempt } from "../lib/attempt-lockout.js";
import { assertHelpStillOpen, HelpEndedError } from "../lib/help-session.js";
import { hashPin } from "../lib/pin-hash.js";
import { prisma } from "../lib/prisma.js";
import { createSession } from "../lib/sessions.js";
import { encryptSecret, SECRET_CONTEXT } from "../lib/secret-box.js";
import { buildIntApp } from "../lib/test-fixtures/int-db.js";
import { base32Decode, timeStep, totpCodeAt } from "../lib/totp.js";

// Who still gets in, against the real schema: what a password reset and a
// password change end, guesses sent all at once, and what a profile's PIN
// keeps from the other people using the account.

const API_TOKEN = "int-test-api-token";
process.env.API_TOKEN = API_TOKEN;

let app: FastifyInstance;

beforeAll(async () => {
  const [{ registerAuthGate }, ...routes] = await Promise.all([
    import("../lib/auth-gate.js"),
    import("./auth.js"),
    import("./access-tokens.js"),
    import("./profiles.js"),
    import("./devices.js"),
    import("./help.js"),
    import("./profile-addons.js"),
    import("./setup-shares.js"),
    import("./ai.js"),
    import("./notifications.js"),
    import("./cover-images.js"),
    import("./profile-documents.js"),
  ]);
  app = await buildIntApp(async (instance) => {
    registerAuthGate(instance);
    for (const route of routes) await instance.register(route.default);
  });
});

const call = (bearer: string | null, options: InjectOptions) =>
  app.inject({
    ...options,
    headers: { ...(bearer ? { authorization: `Bearer ${bearer}` } : {}), ...options.headers },
  });

const login = (username: string, password: string) =>
  call(null, { method: "POST", url: "/auth/login", payload: { username, password } });

const bootstrapAdmin = async () => {
  const response = await call(API_TOKEN, {
    method: "POST",
    url: "/auth/bootstrap",
    payload: { username: "owner", password: "owner-password" },
  });
  expect(response.statusCode).toBe(201);
  return response.json() as { token: string; account: { id: string } };
};

const inviteFriend = async (adminToken: string) => {
  const { invite } = (await call(adminToken, { method: "POST", url: "/auth/invites", payload: {} })).json();
  const payload = { inviteCode: invite.code, username: "friend", password: "friend-password" };
  return (await call(null, { method: "POST", url: "/auth/register", payload })).json() as {
    token: string;
    account: { id: string };
  };
};

/** The password `bootstrapAdmin` or `inviteFriend` gave the account signed in with this token. */
const passwordFor = async (token: string) =>
  `${(await call(token, { method: "GET", url: "/auth/me" })).json().account.username}-password`;

const makeAccessToken = async (token: string) => {
  const response = await call(token, { method: "POST", url: "/auth/tokens", payload: { name: "Script", currentPassword: await passwordFor(token) } });
  expect(response.statusCode).toBe(201);
  return response.json().token as string;
};

const startPairing = async (token: string) => {
  const started = (await call(null, { method: "POST", url: "/devices/pair/start", payload: { name: "TV" } })).json();
  const confirmed = await call(token, { method: "POST", url: "/devices/pair/confirm", payload: { code: started.code, currentPassword: await passwordFor(token) } });
  expect(confirmed.statusCode).toBe(200);
  return () => call(null, { method: "GET", url: "/devices/pair/poll", headers: { "x-pairing-secret": started.pollSecret } });
};

const pairTv = async (token: string) => (await (await startPairing(token))()).json().token as string;

const linkSso = (accountId: string) =>
  prisma.oidcIdentity.create({ data: { accountId, issuer: "https://id.example", subject: `person-${accountId}` } });

const works = async (token: string, url = "/profiles") => (await call(token, { method: "GET", url })).statusCode === 200;

const makeProfile = async (accountId: string, name: string, pin?: string, extra: object = {}) =>
  prisma.profile.create({ data: { accountId, name, pinHash: pin ? await hashPin(pin) : null, ...extra } });

/** Opens a profile, with its PIN if it has one, as the website does; the headers its requests then carry. */
const openProfile = async (token: string, id: string, pin: string) => {
  const response = await call(token, { method: "POST", url: `/profiles/${id}/verify`, payload: { pin } });
  expect(response.statusCode).toBe(200);
  return { "x-profile-id": id, "x-profile-token": response.json().profileToken as string };
};

const turnOnTotp = async (token: string, password: string) => {
  const { secret } = (
    await call(token, { method: "POST", url: "/auth/totp/setup", payload: { currentPassword: password } })
  ).json();
  const codeAt = (offset: number) => totpCodeAt(base32Decode(secret)!, timeStep(Date.now()) + offset);
  const enabled = await call(token, { method: "POST", url: "/auth/totp/enable", payload: { code: codeAt(-1) } });
  expect(enabled.statusCode).toBe(200);
  return { codeAt, recoveryCodes: enabled.json().recoveryCodes as string[] };
};

describe("a password reset", () => {
  const resetFriend = (adminToken: string, id: string) =>
    call(adminToken, {
      method: "POST",
      url: `/auth/accounts/${id}/password`,
      payload: { newPassword: "temporary-pass", adminPassword: "owner-password" },
    });

  it("ends every way in an intruder could have left, and keeps the account's TVs", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const script = await makeAccessToken(friend.token);
    const tv = await pairTv(friend.token);
    const halfPaired = await startPairing(friend.token);
    await linkSso(friend.account.id);
    await call(friend.token, { method: "POST", url: "/auth/totp/setup", payload: { currentPassword: "friend-password" } });
    const adminScript = await makeAccessToken(admin.token);
    await linkSso(admin.account.id);
    expect(await works(script)).toBe(true);

    expect((await resetFriend(admin.token, friend.account.id)).statusCode).toBe(204);

    expect(await works(friend.token, "/auth/me")).toBe(false);
    expect(await works(script)).toBe(false);
    expect((await halfPaired()).statusCode).toBe(404);
    expect(await prisma.oidcIdentity.count({ where: { accountId: friend.account.id } })).toBe(0);
    expect((await prisma.account.findUniqueOrThrow({ where: { id: friend.account.id } })).totpPendingSecret).toBeNull();
    expect(await works(tv, "/devices/me")).toBe(true);
    // Nobody else's.
    expect(await works(adminScript)).toBe(true);
    expect(await prisma.oidcIdentity.count({ where: { accountId: admin.account.id } })).toBe(1);
  });

  it("isn't outlived by a sign-in or a token made from before it", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const before = await prisma.account.findUniqueOrThrow({ where: { id: friend.account.id } });
    expect((await resetFriend(admin.token, friend.account.id)).statusCode).toBe(204);

    // The old password was checked just before the reset; the sign-in comes just after.
    expect(await createSession(before)).toBeNull();
    expect(await prisma.session.count({ where: { accountId: friend.account.id } })).toBe(0);
  });

  it("lets only a sign-in with the temporary password choose the new one without typing it", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    await resetFriend(admin.token, friend.account.id);

    const { token } = (await login("friend", "temporary-pass")).json();
    const change = { method: "POST", url: "/auth/password", payload: { newPassword: "chosen-by-friend" } } as const;
    expect((await call(token, change)).statusCode).toBe(204);
    // Once it is an ordinary password again, it is asked for.
    expect((await call(token, { ...change, payload: { newPassword: "another-password" } })).statusCode).toBe(401);
  });
});

describe("signing in a TV and making an access token", () => {
  const startCode = async () =>
    (await call(null, { method: "POST", url: "/devices/pair/start", payload: { name: "TV" } })).json<{ code: string; pollSecret: string }>();
  const poll = (secret: string) => call(null, { method: "GET", url: "/devices/pair/poll", headers: { "x-pairing-secret": secret } });
  const confirm = (token: string, code: string, extra: object = {}) =>
    call(token, { method: "POST", url: "/devices/pair/confirm", payload: { code, ...extra } });
  const make = (token: string, extra: object = {}) => call(token, { method: "POST", url: "/auth/tokens", payload: { name: "Script", ...extra } });

  it("takes the account's own password, and a refusal uses nothing up", async () => {
    const admin = await bootstrapAdmin();
    const { token } = await inviteFriend(admin.token);
    const { code, pollSecret } = await startCode();

    for (const attempt of [(extra: object) => confirm(token, code, extra), (extra: object) => make(token, extra)]) {
      const missing = await attempt({});
      expect([missing.statusCode, missing.json().code]).toEqual([422, "password_required"]);
      const wrong = await attempt({ currentPassword: "owner-password" });
      expect([wrong.statusCode, wrong.json().code]).toEqual([401, "password_incorrect"]);
    }
    expect((await poll(pollSecret)).statusCode).toBe(202);
    expect(await prisma.accessToken.count()).toBe(0);

    expect((await confirm(token, code, { currentPassword: "friend-password" })).statusCode).toBe(200);
    expect((await poll(pollSecret)).statusCode).toBe(200);
    expect((await make(token, { currentPassword: "friend-password" })).statusCode).toBe(201);
  });

  it("counts wrong passwords towards the sign-in lockout, but not one left out", async () => {
    const { token } = await bootstrapAdmin();
    const { code } = await startCode();
    for (let i = 0; i < 3; i += 1) expect((await make(token)).statusCode).toBe(422);
    for (let i = 0; i < 3; i += 1) expect((await make(token, { currentPassword: `guess-${i}` })).statusCode).toBe(401);
    for (let i = 3; i < 5; i += 1) expect((await confirm(token, code, { currentPassword: `guess-${i}` })).statusCode).toBe(401);

    expect((await confirm(token, code, { currentPassword: "owner-password" })).statusCode).toBe(429);
    expect((await make(token, { currentPassword: "owner-password" })).statusCode).toBe(429);
    expect((await login("owner", "owner-password")).statusCode).toBe(429);
  });

  it("lets API_TOKEN sign a TV in without one", async () => {
    await bootstrapAdmin();
    const { code } = await startCode();
    expect((await confirm(API_TOKEN, code)).statusCode).toBe(200);
  });

  it("doesn't sign a TV in from a browser signed out while its password was checked", async () => {
    const { token, account } = await bootstrapAdmin();
    const { code, pollSecret } = await startCode();

    // A password change holds the account's row while it ends the other sign-ins.
    let confirming: ReturnType<typeof confirm> | undefined;
    await prisma.$transaction(async (tx) => {
      await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${account.id}::uuid FOR UPDATE`;
      confirming = confirm(token, code, { currentPassword: "owner-password" });
      void confirming.then(() => undefined);
      // Until it is waiting for that row, its password already checked.
      for (let i = 0; i < 100; i += 1) {
        const [{ waiting }] = await tx.$queryRaw<[{ waiting: bigint }]>`SELECT count(*) AS waiting FROM pg_locks WHERE NOT granted`;
        if (waiting > 0n) break;
        await new Promise((resolve) => setTimeout(resolve, 50));
      }
      await tx.session.deleteMany({ where: { accountId: account.id } });
    }, { timeout: 15_000 });

    expect((await confirming!).statusCode).toBe(401);
    expect((await poll(pollSecret)).statusCode).toBe(202);
  });
});

describe("changing a password or signing out everywhere", () => {
  it("deletes access tokens with a password change, unless told to keep them", async () => {
    const { token } = await bootstrapAdmin();
    const script = await makeAccessToken(token);
    const change = (currentPassword: string, newPassword: string, extra: object = {}) =>
      call(token, { method: "POST", url: "/auth/password", payload: { currentPassword, newPassword, ...extra } });

    expect((await change("owner-password", "second-password", { revokeAccessTokens: false })).statusCode).toBe(204);
    expect(await works(script)).toBe(true);
    expect((await change("second-password", "third-password")).statusCode).toBe(204);
    expect(await works(script)).toBe(false);
  });

  it("does the same when signing out everywhere else", async () => {
    const { token } = await bootstrapAdmin();
    const script = await makeAccessToken(token);
    const signOut = (payload: object) => call(token, { method: "POST", url: "/auth/sessions/revoke-others", payload });

    expect((await signOut({ revokeAccessTokens: false })).json().accessTokens).toBe(0);
    expect(await works(script)).toBe(true);
    expect((await signOut({})).json().accessTokens).toBe(1);
    expect(await works(script)).toBe(false);
  });

  it("stops a TV that was confirmed but hasn't signed in yet", async () => {
    const { token } = await bootstrapAdmin();
    for (const signOutTvs of [
      { method: "POST", url: "/auth/sessions/revoke-others", payload: { includeTvs: true } },
      { method: "DELETE", url: "/devices" },
      {
        method: "POST",
        url: "/auth/password",
        payload: { currentPassword: "owner-password", newPassword: "second-password", signOutTvs: true },
      },
    ] as const) {
      const poll = await startPairing(token);
      expect((await call(token, signOutTvs)).statusCode).toBeLessThan(300);
      expect((await poll()).statusCode).toBe(404);
    }
    expect(await prisma.device.count()).toBe(0);
  });

  it("lets one of two changes made at once win, not both", async () => {
    const { token } = await bootstrapAdmin();
    const change = (newPassword: string) =>
      call(token, { method: "POST", url: "/auth/password", payload: { currentPassword: "owner-password", newPassword } });

    const statuses = (await Promise.all([change("password-one"), change("password-two")])).map((r) => r.statusCode).sort();

    expect(statuses[0]).toBe(204);
    expect([401, 409]).toContain(statuses[1]);
  });
});

describe("guesses sent all at once", () => {
  it("allows no more of them than one after another would", async () => {
    const attempts = await Promise.all(Array.from({ length: 20 }, () => beginAttempt("pinattempts:race")));

    expect(attempts.filter((attempt) => !attempt.locked)).toHaveLength(5);
  });

  it("stops at five for a profile's PIN, and says so in recent activity", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Private", "4321");
    const guess = (pin: string) => call(token, { method: "POST", url: `/profiles/${profile.id}/verify`, payload: { pin } });

    const statuses = (await Promise.all(Array.from({ length: 12 }, (_, i) => guess(`90${10 + i}`)))).map((r) => r.statusCode);

    expect(statuses.filter((status) => status === 401)).toHaveLength(5);
    expect(statuses.filter((status) => status === 429)).toHaveLength(7);
    expect((await guess("4321")).statusCode).toBe(429);
    const { events } = (await call(token, { method: "GET", url: "/auth/activity" })).json();
    expect(events.filter((event: { kind: string }) => event.kind === "pin_locked")).toMatchObject([{ detail: "Private" }]);
  });

  it("gives each browser its own five, under a limit for the profile", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Private", "4321");
    const guess = async (as: string, pin: string) =>
      (await call(as, { method: "POST", url: `/profiles/${profile.id}/verify`, payload: { pin } })).statusCode;
    const anotherBrowser = async () => (await login("owner", "owner-password")).json().token as string;
    const sibling = await anotherBrowser();
    for (let i = 0; i < 5; i++) expect(await guess(sibling, "9999")).toBe(401);
    expect(await guess(sibling, "4321")).toBe(429);

    // The owner's own browser still opens it, which starts the profile's count over.
    expect(await guess(token, "4321")).toBe(200);

    let wrong = 0;
    for (let browser = 0; browser < 4; browser++) {
      const next = await anotherBrowser();
      for (let i = 0; i < 5; i++) if ((await guess(next, "9999")) === 401) wrong += 1;
    }
    expect(wrong).toBe(15);
    expect(await guess(token, "4321")).toBe(429);
  });

  it("counts them the same through every route that takes the PIN", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Private", "4321");
    await makeProfile(account.id, "Another");
    const url = `/profiles/${profile.id}`;
    const wrong = { currentPin: "0000" };

    const statuses: number[] = [];
    for (const options of [
      { method: "PATCH", url, payload: { pin: "1111", ...wrong } },
      { method: "PATCH", url, payload: { name: "Mine", ...wrong } },
      { method: "DELETE", url, payload: wrong },
      { method: "POST", url: `${url}/addon-url/rotate`, payload: wrong },
      { method: "POST", url: `${url}/verify`, payload: { pin: "0000" } },
      { method: "DELETE", url, payload: { currentPin: "4321" } },
    ] as const) {
      statuses.push((await call(token, options)).statusCode);
    }

    expect(statuses).toEqual([401, 401, 401, 401, 401, 429]);
  });

  it("still lets the right PIN in on the last guess, and starts the count over", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Private", "4321");
    const guess = async (pin: string) =>
      (await call(token, { method: "POST", url: `/profiles/${profile.id}/verify`, payload: { pin } })).statusCode;

    for (let i = 0; i < 4; i += 1) expect(await guess("0000")).toBe(401);
    expect(await guess("4321")).toBe(200);
    for (let i = 0; i < 4; i += 1) expect(await guess("0000")).toBe(401);
    expect(await guess("4321")).toBe(200);
  });

  it("takes back only the attempt that is released, its lockout included", async () => {
    const key = "loginattempts:release";
    for (let i = 0; i < 4; i += 1) await beginAttempt(key);
    const fifth = (await beginAttempt(key)) as StartedAttempt;
    expect(fifth.startedLock).not.toBeNull();
    expect((await beginAttempt(key)).locked).toBe(true);

    await releaseAttempt(key, fifth);

    expect(await beginAttempt(key)).toMatchObject({ locked: false, countBefore: 4 });
    expect((await beginAttempt(key)).locked).toBe(true);
  });

  it("locks the two-factor step for an account whatever address the codes come from", async () => {
    const { token, account } = await bootstrapAdmin();
    const { recoveryCodes } = await turnOnTotp(token, "owner-password");
    const { challenge } = (await login("owner", "owner-password")).json();
    const answer = (code: object, remoteAddress: string) =>
      call(null, { method: "POST", url: "/auth/login/totp", payload: { challenge, ...code }, remoteAddress });

    for (let i = 0; i < 10; i += 1) {
      expect((await answer({ recoveryCode: "aaaa-bbbb-cccc" }, `203.0.113.${i + 1}`)).statusCode).toBe(401);
    }
    expect((await answer({ recoveryCode: recoveryCodes[0] }, "198.51.100.1")).statusCode).toBe(429);
    // A right password doesn't start the codes over.
    expect((await login("owner", "owner-password")).json().totpRequired).toBe(true);
    expect((await answer({ recoveryCode: recoveryCodes[0] }, "198.51.100.1")).statusCode).toBe(429);

    await prisma.kV.deleteMany({ where: { key: `totpattempts:${account.id}` } });
    expect((await answer({ recoveryCode: recoveryCodes[0] }, "198.51.100.1")).statusCode).toBe(200);
  });

  it("counts one IPv6 connection's addresses together", async () => {
    await bootstrapAdmin();
    const guess = (remoteAddress: string, password = "wrong-password") =>
      call(null, { method: "POST", url: "/auth/login", payload: { username: "owner", password }, remoteAddress });

    for (let i = 1; i <= 5; i += 1) expect((await guess(`2001:db8:1:2::${i}`)).statusCode).toBe(401);
    expect((await guess("2001:db8:1:2::99")).statusCode).toBe(429);
    expect((await guess("2001:db8:1:3::1", "owner-password")).statusCode).toBe(200);
  });
});

describe("the admin's actions on other accounts", () => {
  it("asks for the admin's password before removing one", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const remove = (payload: object) =>
      call(admin.token, { method: "DELETE", url: `/auth/accounts/${friend.account.id}`, payload });

    expect((await remove({})).statusCode).toBe(401);
    expect((await remove({ adminPassword: "wrong-password" })).statusCode).toBe(401);
    expect(await prisma.account.count()).toBe(2);
    expect((await remove({ adminPassword: "owner-password" })).statusCode).toBe(204);
  });

  it("asks for a code too when the admin has two-factor on", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const { codeAt, recoveryCodes } = await turnOnTotp(admin.token, "owner-password");
    const base = `/auth/accounts/${friend.account.id}`;
    const actions = [
      { method: "POST", url: `${base}/password`, payload: { newPassword: "temporary-pass" } },
      { method: "POST", url: `${base}/make-admin`, payload: {} },
      { method: "DELETE", url: base, payload: {} },
    ] as const;
    const run = (action: (typeof actions)[number], proof: object) =>
      call(admin.token, { ...action, payload: { ...action.payload, adminPassword: "owner-password", ...proof } });

    for (const action of actions) {
      const passwordOnly = await run(action, {});
      expect([passwordOnly.statusCode, passwordOnly.json().code]).toEqual([401, "totp_required"]);
    }
    expect((await run(actions[0], { code: "000000" })).statusCode).toBe(401);
    expect((await run(actions[0], { code: codeAt(0) })).statusCode).toBe(204);
    expect((await run(actions[2], { recoveryCode: recoveryCodes[0] })).statusCode).toBe(204);
    // The operator's token is asked for neither.
    expect(await prisma.account.count()).toBe(1);
  });
});

describe("what a PIN keeps from the rest of the account", () => {
  it("holds against a helper on a profile that shares the main profile's addons", async () => {
    const admin = await bootstrapAdmin();
    const main = await prisma.profile.create({
      data: { accountId: admin.account.id, name: "Main", createdAt: new Date("2020-01-01") },
    });
    const kid = await makeProfile(admin.account.id, "Open", undefined, { usesPrimaryAddons: true });
    const friend = await inviteFriend(admin.token);
    const device = await prisma.device.create({
      data: { name: "TV", tokenHash: "x", accountId: admin.account.id },
    });
    await prisma.helpSession.create({
      data: {
        codeHash: "h",
        deviceId: device.id,
        profileId: kid.id,
        helperAccountId: friend.account.id,
        expiresAt: new Date(Date.now() + 60_000),
      },
    });
    const readMain = async () => (await call(friend.token, { method: "GET", url: `/profiles/${main.id}/addons` })).statusCode;
    expect(await readMain()).toBe(200);

    await prisma.profile.update({ where: { id: main.id }, data: { pinHash: await hashPin("4321") } });

    expect(await readMain()).toBe(404);
    const [session] = await prisma.helpSession.findMany();
    const view = (await call(friend.token, { method: "GET", url: `/help/sessions/${session!.id}` })).json();
    expect(view.session).toMatchObject({ addonsProfileId: main.id, addonsLocked: true });
  });

  it("lets a helper change addons only while help is on, and nothing else of the profile's", async () => {
    const admin = await bootstrapAdmin();
    const profile = await makeProfile(admin.account.id, "Gran");
    const friend = await inviteFriend(admin.token);
    const device = await prisma.device.create({ data: { name: "TV", tokenHash: "x", accountId: admin.account.id } });
    const session = await prisma.helpSession.create({
      data: {
        codeHash: "h",
        deviceId: device.id,
        profileId: profile.id,
        helperAccountId: friend.account.id,
        expiresAt: new Date(Date.now() + 60_000),
      },
    });

    const names = await call(friend.token, { method: "GET", url: `/profiles/${profile.id}/provider-keys/names` });
    expect([names.statusCode, names.json().code]).toEqual([403, "help_session"]);
    const covers = await call(friend.token, { method: "POST", url: `/profiles/${profile.id}/collections/cover-images`, payload: { data: "AAAA", shape: "POSTER" } });
    expect([covers.statusCode, covers.json().code]).toEqual([403, "help_session"]);

    // Stopped while the change was on its way to the database.
    const request = { helpChangeSessionId: session.id };
    await expect(prisma.$transaction((tx) => assertHelpStillOpen(tx, request))).resolves.toBeUndefined();
    await prisma.helpSession.update({ where: { id: session.id }, data: { endedAt: new Date() } });
    await expect(prisma.$transaction((tx) => assertHelpStillOpen(tx, request))).rejects.toBeInstanceOf(HelpEndedError);
  });

  it("ends help on a profile when its PIN is set", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Mine");
    const device = await prisma.device.create({ data: { name: "TV", tokenHash: "x", accountId: account.id } });
    await prisma.helpSession.create({
      data: { codeHash: "h", deviceId: device.id, profileId: profile.id, expiresAt: new Date(Date.now() + 60_000) },
    });

    const set = await call(token, {
      method: "PATCH",
      url: `/profiles/${profile.id}`,
      headers: await openProfile(token, profile.id, ""),
      payload: { pin: "4321" },
    });

    expect(set.statusCode).toBe(200);
    expect((await prisma.helpSession.findFirstOrThrow()).endedAt).not.toBeNull();
  });

  it("won't replace a PIN other than the one that was checked", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Private", "4321");
    const change = (pin: string) =>
      call(token, { method: "PATCH", url: `/profiles/${profile.id}`, payload: { pin, currentPin: "4321" } });

    const statuses = (await Promise.all([change("1111"), change("2222")])).map((r) => r.statusCode).sort();

    expect(statuses[0]).toBe(200);
    expect([401, 409]).toContain(statuses[1]);
  });

  it("hides a setup link holding a locked profile's addons, made from a profile that shares them", async () => {
    const { token, account } = await bootstrapAdmin();
    const main = await prisma.profile.create({
      data: { accountId: account.id, name: "Main", pinHash: await hashPin("4321"), createdAt: new Date("2020-01-01") },
    });
    const open = await makeProfile(account.id, "Open", undefined, { usesPrimaryAddons: true });
    const share = (addonCount: number, addonsProfileId: string | null, codeHash: string) =>
      prisma.setupShare.create({
        data: {
          codeHash,
          code: encryptSecret(SECRET_CONTEXT.setupShareCode, "ABCDEFGHJKMN"),
          accountId: account.id,
          profileId: open.id,
          addonsProfileId,
          label: codeHash,
          snapshot: "x",
          addonCount,
          hasSettings: false,
          expiresAt: new Date(Date.now() + 60_000),
        },
      });
    await share(1, main.id, "from-main");
    await share(1, null, "before-this-was-recorded");
    await share(0, null, "no-addons");
    const shown = async (headers: Record<string, string> = {}) => {
      const { shares } = (await call(token, { method: "GET", url: "/setup-shares", headers })).json();
      return (shares as { label: string; code: string | null }[]).filter((row) => row.code).map((row) => row.label).sort();
    };

    expect(await shown()).toEqual(["no-addons"]);
    expect(await shown(await openProfile(token, main.id, "4321"))).toEqual(["from-main", "no-addons"]);
  });

  it("asks for a PIN profile before the AI provider its history goes to can change", async () => {
    const { token, account } = await bootstrapAdmin();
    const open = await makeProfile(account.id, "Open");
    const config = { url: "https://ai.example/v1/chat/completions", headers: { Authorization: "Bearer k" }, payload: { model: "m" } };
    const save = async (headers: Record<string, string>) =>
      (await call(token, { method: "POST", url: "/ai/config", payload: { config }, headers })).statusCode;
    // Nothing to protect yet, and a kids profile's PIN isn't a reason to ask.
    await makeProfile(account.id, "Kid", "1111", { isKidsProfile: true });
    expect(await save({ "x-profile-id": open.id })).toBe(200);

    const locked = await makeProfile(account.id, "Private", "4321");

    expect(await save({ "x-profile-id": open.id })).toBe(403);
    expect(await save({ "x-profile-id": locked.id })).toBe(403);
    expect((await call(token, { method: "DELETE", url: "/ai/config" })).statusCode).toBe(403);
    expect(await save(await openProfile(token, locked.id, "4321"))).toBe(200);
  });
});

describe("a TV that belongs to no account", () => {
  it("is refused once there are accounts, whose profiles it would all see", async () => {
    const { hashSecret } = await import("../lib/device-token.js");
    await prisma.device.create({ data: { name: "Old", tokenHash: hashSecret("fdt_orphan") } });
    expect(await works("fdt_orphan", "/devices/me")).toBe(true);

    // Made straight in the table: creating the first account gives it such TVs.
    await prisma.account.create({ data: { username: "owner", passwordHash: "x", isAdmin: true } });

    expect(await works("fdt_orphan", "/devices/me")).toBe(false);
  });
});

describe("where an account's alerts go", () => {
  const subscribe = (profileId: string, sessionId: string | null, name: string) =>
    prisma.pushSubscription.create({
      data: { endpoint: `https://push.example/${name}`, p256dh: "p", auth: "a", profileId, sessionId },
    });
  const left = async () => (await prisma.pushSubscription.findMany()).map((row) => row.endpoint.split("/").pop()).sort();
  const sessionOf = async (token: string) => (await call(token, { method: "GET", url: "/auth/me" })).json().sessionId as string;

  it("stop with the sign-in that turned them on", async () => {
    const { token, account } = await bootstrapAdmin();
    const profile = await makeProfile(account.id, "Mine");
    const other = (await login("owner", "owner-password")).json().token as string;
    await subscribe(profile.id, await sessionOf(token), "here");
    await subscribe(profile.id, await sessionOf(other), "other");
    await subscribe(profile.id, null, "older");

    await call(token, { method: "POST", url: "/auth/sessions/revoke-others", payload: {} });
    expect(await left()).toEqual(["here", "older"]);

    await call(token, { method: "POST", url: "/auth/logout" });
    expect(await left()).toEqual(["older"]);
  });

  it("all stop with a password reset", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const profile = await makeProfile(friend.account.id, "Theirs");
    await subscribe(profile.id, null, "older");
    await call(admin.token, {
      method: "POST",
      url: `/auth/accounts/${friend.account.id}/password`,
      payload: { newPassword: "temporary-pass", adminPassword: "owner-password" },
    });
    expect(await left()).toEqual([]);
  });

  it("show in recent activity when added or moved, and only the admin's own move keeps the server's alerts", async () => {
    const admin = await bootstrapAdmin();
    const friend = await inviteFriend(admin.token);
    const profile = await makeProfile(friend.account.id, "Theirs");
    const headers = { "x-profile-id": profile.id };
    const added = await call(friend.token, {
      method: "POST",
      url: "/notifications/channels",
      headers,
      payload: { kind: "ntfy", name: "Phone", url: "https://8.8.8.8/one" },
    });
    expect(added.statusCode).toBe(201);
    const { id } = added.json().channel;
    // Theirs once, when they were the admin.
    await prisma.notificationChannel.update({ where: { id }, data: { adminAlerts: true } });

    const change = (payload: object) =>
      call(friend.token, { method: "PATCH", url: `/notifications/channels/${id}`, headers, payload });
    expect((await change({ name: "My phone" })).json().channel.adminAlerts).toBe(true);
    expect((await change({ url: "https://8.8.8.8/two" })).json().channel.adminAlerts).toBe(false);

    const { events } = (await call(friend.token, { method: "GET", url: "/auth/activity" })).json();
    const kinds = events.map((event: { kind: string; detail: string }) => [event.kind, event.detail]);
    expect(kinds).toContainEqual(["notification_channel_added", "Phone"]);
    expect(kinds.filter(([kind]: string[]) => kind === "notification_channel_changed")).toEqual([
      ["notification_channel_changed", "My phone"],
    ]);
  });
});

describe("profile names and numbers", () => {
  it("have a limit", async () => {
    const { token, account } = await bootstrapAdmin();
    const add = (name: string) => call(token, { method: "POST", url: "/profiles", payload: { name } });
    expect((await add("x".repeat(81))).statusCode).toBe(400);
    expect((await add("x".repeat(80))).statusCode).toBe(201);
    await prisma.profile.createMany({ data: Array.from({ length: 200 }, (_, i) => ({ name: `P${i}`, accountId: account.id })) });
    const refused = await add("One more");
    expect([refused.statusCode, refused.json().code]).toEqual([409, "too_many_profiles"]);
  });
});
