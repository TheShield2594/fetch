import type { Prisma } from "@prisma/client";
import type { FastifyInstance, FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { requireLinkHolder, retireProfileLinks } from "../lib/account-links.js";
import { resolveKidsRulesWrite } from "../lib/kids-rules.js";
import { accountScope } from "../lib/request-auth.js";
import { createProfileForRequest, MAX_PROFILE_NAME, PROFILE_NAME_ERROR } from "../lib/profile-create.js";
import { prisma } from "../lib/prisma.js";
import { peekProfileCollections } from "../lib/profile-collections.js";
import { writeProfileGuarded } from "../lib/parental-write.js";
import { addressKey } from "../lib/address-key.js";
import { beginPinAttempt, clearPinAttempts } from "../lib/attempt-lockout.js";
import { mintProfileToken, PROFILE_TOKEN_TTL_MS } from "../lib/profile-token.js";
import { clearAuthCookies, isWebClient, PROFILE_COOKIE, setProfileCookie } from "../lib/session-cookie.js";
import {
  hasParentalAuthority,
  hasValidProfileToken,
  invalidateProfileCache,
  isActingAsProfile,
  isLastGrownUpProfile,
  isSignedAddonRequestFor,
  LAST_GROWN_UP_RESPONSE,
  lockAccountForGrownUpCheck,
  mayEditProfile,
  loosensParentalLimits,
  ownsProfile,
  PARENTAL_AUTHORITY_RESPONSE,
} from "../lib/profile.js";
import { hashPin, isValidPinFormat, needsRehash, PIN_FORMAT_ERROR, pinMatches } from "../lib/pin-hash.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { stringParams, uuidSchema, optionalBody, parsedFields } from "../lib/request-schema.js";
import { parseProfileAttributes, PROFILE_VIEW_SELECT, toProfileView } from "../lib/profile-view.js";
import { deleteProfileConnectionState } from "../lib/profile-connections.js";
import { resetTraktClient } from "../lib/trakt-client.js";
import { recordAccountEvent } from "../lib/account-events.js";
import { verifyOwnPassword } from "../lib/own-password.js";
import { clearProfilePin } from "../lib/account-admin.js";
import { isServiceRequest } from "../lib/service-request.js";
import { stremioManifestFor } from "../lib/stremio-secret.js";
import type { AddonUrlRotateResponse, StremioKeyGenerationResponse } from "@fetch/shared";


/**
 * The answer to a successful verify. A TV (or any bearer client) gets the
 * profile token in the body and sends it back as `x-profile-token`. The website
 * gets it as an HttpOnly cookie instead and never sees it, which keeps it out of
 * reach of any script on the page — the same reason the session moved there.
 */
const verifiedResponse = (
  request: FastifyRequest,
  reply: FastifyReply,
  profile: { id: string; name: string },
  // The PIN hash as stored now, which the token is bound to.
  pinHash: string | null
) => {
  const profileToken = mintProfileToken(profile.id, pinHash);
  if (isWebClient(request)) {
    setProfileCookie(request, reply, profileToken, PROFILE_TOKEN_TTL_MS / 1000);
    return reply.code(200).send({ id: profile.id, name: profile.name });
  }
  return reply.code(200).send({ id: profile.id, name: profile.name, profileToken });
};

/**
 * Re-hashes a PIN that just verified against a pre-scrypt (unsalted SHA-256)
 * hash, so existing PINs move to the salted KDF the first time they're used
 * instead of every household having to set theirs again. Best-effort: a failed
 * write must not turn a correct PIN into a rejected one.
 *
 * Resolves to the hash now stored, which is what a profile token has to be
 * minted under.
 */
const upgradePinHashIfNeeded = async (
  app: FastifyInstance,
  profileId: string,
  pin: string,
  pinHash: string
): Promise<string> => {
  if (!needsRehash(pinHash)) return pinHash;
  try {
    const upgraded = await hashPin(pin);
    // Only over the hash that was just checked: a PIN changed meanwhile stays.
    const { count } = await prisma.profile.updateMany({ where: { id: profileId, pinHash }, data: { pinHash: upgraded } });
    invalidateProfileCache();
    return count === 1 ? upgraded : pinHash;
  } catch (error) {
    app.log.warn({ err: error, profileId }, "Failed to upgrade a legacy PIN hash");
    return pinHash;
  }
};

/**
 * A PIN-protected profile that is the *subject* of the request, not the one the
 * caller is in, wants its PIN or token. Deliberately not
 * `profile_verification_required`: the web client reads that code as "your
 * active profile's token lapsed" and drops the active profile, which would
 * throw someone out of their own profile for looking at another one.
 */
const TARGET_PROFILE_LOCKED_RESPONSE = {
  error: "Enter this profile's PIN to change or inspect it",
  code: "profile_pin_required",
} as const;

/** Who is typing PINs: the browser, TV or token, and for `API_TOKEN` the address. */
const pinCaller = (request: FastifyRequest): string => {
  const auth = request.auth;
  if (auth?.kind === "session") return `s:${auth.sessionId}`;
  if (auth?.kind === "device") return `d:${auth.deviceId}`;
  if (auth?.kind === "pat") return `t:${auth.tokenId}`;
  return `a:${addressKey(request.ip)}`;
};

type PinCheck = { ok: true } | { ok: false; status: 401 | 429; body: object };

/**
 * Checks a PIN typed for a profile, counting the guess before it is checked
 * (`beginPinAttempt`). The guess that locks the caller or the profile goes in the account's
 * recent activity.
 */
const checkPin = async (
  request: FastifyRequest,
  profile: { id: string; name: string; accountId: string | null },
  pinHash: string,
  raw: unknown,
  wrong: string
): Promise<PinCheck> => {
  const attempt = await beginPinAttempt(profile.id, pinCaller(request));
  if (attempt.locked) {
    return {
      ok: false,
      status: 429,
      body: { error: "Too many incorrect attempts. Try again later.", retryAfterSec: attempt.retryAfterSec },
    };
  }
  const pin = typeof raw === "string" ? raw.trim() : "";
  if (!pin || !(await pinMatches(pin, pinHash))) {
    if (attempt.startedLock && profile.accountId) {
      await recordAccountEvent(profile.accountId, "pin_locked", { request, detail: profile.name });
    }
    return { ok: false, status: 401, body: { error: wrong } };
  }
  await clearPinAttempts(profile.id);
  return { ok: true };
};

const WRONG_CURRENT_PIN = "Incorrect current PIN";

/**
 * `checkPin` for a change that asks for the PIN only if the caller didn't send
 * it. No PIN at all is not counted: the caller may not have known one was
 * needed.
 */
const checkCurrentPin = async (
  request: FastifyRequest,
  profile: { id: string; name: string; accountId: string | null },
  pinHash: string,
  raw: unknown
): Promise<PinCheck> =>
  typeof raw === "string" && raw.trim()
    ? checkPin(request, profile, pinHash, raw, WRONG_CURRENT_PIN)
    : { ok: false, status: 401, body: TARGET_PROFILE_LOCKED_RESPONSE };

/**
 * The profile a route was asked about, or null when it doesn't exist or belongs
 * to another account. Callers answer both with the same 404.
 */
const findOwnedProfileRow = async (request: FastifyRequest, id: string) => {
  const profile = await prisma.profile.findUnique({ where: { id } });
  return profile && ownsProfile(request, profile) ? profile : null;
};

const idParamsSchema = {
  type: "object",
  required: ["id"],
  properties: { id: uuidSchema },
} as const;
const BY_ID = { schema: { params: idParamsSchema } };

// The bodies are declared without rules. Their fields are checked by the
// handlers and lib/profile-view.ts, whose sentences say what each needs, and
// a PIN or password that doesn't parse still counts as a wrong attempt. A
// missing body reads as an empty one, as it always has. (`parental` may also
// arrive flat, as its own fields: see parseProfileAttributes.)
const PROFILE_FIELDS = ["name", "pin", "avatarColorHex", "avatarId", "profileBackgroundId", "parental"];
const withBody = (fields: string[], params?: Record<string, unknown>) =>
  optionalBody(parsedFields(...fields), params ? { params } : {});
const CREATE_OPTIONS = withBody(PROFILE_FIELDS);
const UPDATE_OPTIONS = withBody([...PROFILE_FIELDS, "currentPin"], idParamsSchema);
const DELETE_OPTIONS = {
  ...withBody(["currentPin"], idParamsSchema),
  config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
};
// The add-on service's routes answer any wrong id with 404, as if they weren't there.
const SERVICE_BY_ID = { schema: { params: stringParams("id") } };

const profilesRoutes: FastifyPluginAsync = async (app) => {
  app.get("/profiles", async (request) => {
    const scope = accountScope(request);
    const profiles = await prisma.profile.findMany({
      where: scope ? { accountId: scope } : {},
      orderBy: { createdAt: "asc" },
      select: PROFILE_VIEW_SELECT,
    });

    return { profiles: profiles.map(toProfileView) };
  });

  app.post<{ Body: unknown }>("/profiles", CREATE_OPTIONS, async (request, reply) => {
    // The rules live in lib/profile-create.ts, shared with the account import.
    const created = await createProfileForRequest(request, request.body);
    if (!created.ok) return reply.code(created.status).send(created.body);
    invalidateProfileCache();

    return reply.code(201).send({ profile: toProfileView(created.profile) });
  });

  // Locks the profile in use on this browser: expires the website's profile
  // cookie, so the PIN is needed again. The page can't do that itself — the
  // cookie is HttpOnly. A TV forgets its own `x-profile-token` instead.
  app.post("/profiles/lock", async (request, reply) => {
    clearAuthCookies(request, reply, [PROFILE_COOKIE]);
    return reply.code(204).send();
  });

  app.post<{ Params: { id: string }; Body: { pin?: unknown } | undefined }>(
    "/profiles/:id/verify",
    { ...withBody(["pin"], idParamsSchema), config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const profile = await findOwnedProfileRow(request, request.params.id);
      if (!profile) return reply.code(404).send({ error: "Profile not found" });

      if (!profile.pinHash) return verifiedResponse(request, reply, profile, null);

      const check = await checkPin(request, profile, profile.pinHash, request.body?.pin, "Incorrect PIN");
      if (!check.ok) return reply.code(check.status).send(check.body);

      const storedPinHash = await upgradePinHashIfNeeded(app, profile.id, String(request.body?.pin).trim(), profile.pinHash);
      return verifiedResponse(request, reply, profile, storedPinHash);
    },
  );

  type PatchBody = { name?: unknown; pin?: unknown; currentPin?: unknown } | undefined;
  app.patch<{ Params: { id: string }; Body: PatchBody }>("/profiles/:id", UPDATE_OPTIONS, async (request, reply) => {
    const profile = await findOwnedProfileRow(request, request.params.id);
    if (!profile) return reply.code(404).send({ error: "Profile not found" });

    const body = request.body ?? {};
    const attributes = parseProfileAttributes(body);
    if (!attributes.ok) return reply.code(400).send({ error: attributes.error });
    const data: { name?: string; pinHash?: string | null } & typeof attributes.data &
      Partial<Pick<Prisma.ProfileUpdateInput, "kidsRules" | "kidsRulesUpdatedAt">> = { ...attributes.data };

    if (body.name !== undefined) {
      if (typeof body.name !== "string" || !body.name.trim()) {
        return reply.code(400).send({ error: "name must be a non-empty string when provided" });
      }
      data.name = body.name.trim();
      if (data.name.length > MAX_PROFILE_NAME) return reply.code(400).send({ error: PROFILE_NAME_ERROR });
    }

    // Loosening a profile's parental limits is a grown-up's call, wherever the
    // request comes from: a kids profile may tighten its own, never lift them.
    if (loosensParentalLimits(profile, attributes.data) && !(await hasParentalAuthority(request))) {
      return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
    }

    // Kids rules are a grown-up's to set, tighter or looser: a kids profile
    // can't change its own. Of two writes, the one that changed them later
    // wins (lib/kids-rules.ts).
    if (attributes.kidsRules) {
      if (!(await hasParentalAuthority(request))) return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
      const kidsRules = resolveKidsRulesWrite(profile, attributes.kidsRules);
      if (!kidsRules.ok) return reply.code(400).send({ error: kidsRules.error });
      // Null: what is stored changed later than this write, so it stays.
      if (kidsRules.data) Object.assign(data, kidsRules.data);
    }

    // pin: omitted = leave as-is, null = remove PIN protection, string = set/change PIN.
    if (body.pin !== undefined) {
      let nextPin: string | null = null;
      if (body.pin === null) {
        data.pinHash = null;
      } else if (typeof body.pin === "string" && body.pin.trim()) {
        nextPin = body.pin.trim();
        if (!isValidPinFormat(nextPin)) {
          return reply.code(400).send({ error: PIN_FORMAT_ERROR });
        }
      } else {
        return reply.code(400).send({ error: "pin must be a non-empty string or null when provided" });
      }

      // Changing or removing an *existing* PIN requires proving you know it —
      // otherwise PIN protection is meaningless from Settings (anyone with app
      // access could strip it without ever seeing the PIN). Setting a PIN for
      // the first time needs no proof, since there's nothing to bypass yet —
      // but then it has to be *your* profile: a first PIN set on someone else's
      // locks them out of it, and removing it needs the PIN they never chose.
      if (!profile.pinHash && nextPin && !(await isActingAsProfile(request, profile.id))) {
        return reply.code(403).send({
          error: "Switch to this profile to set its PIN",
          code: "profile_not_active",
        });
      }

      if (profile.pinHash) {
        const check = await checkPin(request, profile, profile.pinHash, body.currentPin, WRONG_CURRENT_PIN);
        if (!check.ok) return reply.code(check.status).send(check.body);
      }

      // Derived only once the caller has proved the current PIN — scrypt is
      // deliberately expensive, and a rejected request shouldn't buy any of it.
      if (nextPin) data.pinHash = await hashPin(nextPin);
    }

    if (Object.keys(data).length === 0) {
      if (attributes.kidsRules) {
        // Only kids rules older than the stored ones: answer with what is kept.
        const current = await prisma.profile.findUnique({ where: { id: profile.id }, select: PROFILE_VIEW_SELECT });
        if (current) return { profile: toProfileView(current) };
      }
      return reply.code(400).send({ error: "Nothing to update" });
    }

    // Any other change to a PIN-protected profile — its name, picture or
    // parental fields — needs the same proof that opening it does: its profile
    // token, or its PIN. (A PIN change has just checked `currentPin` above.)
    if (profile.pinHash && body.pin === undefined && !mayEditProfile(request, profile)) {
      const check = await checkCurrentPin(request, profile, profile.pinHash, body.currentPin);
      if (!check.ok) return reply.code(check.status).send(check.body);
    }

    // The parental check above and this write are one step: a parental field
    // only lands if the limits are still the ones it was checked against, so
    // a grown-up tightening them meanwhile can't be undone by this request.
    // In a transaction that locks the acting profile while authority is
    // asked, so a PIN set on it (or kids mode turned on) meanwhile waits for
    // the write instead of slipping in between (#678).
    const written = await prisma.$transaction(async (tx) => {
      const result = await writeProfileGuarded(profile.id, data, {
        checkAuthority: () => hasParentalAuthority(request, tx, { lockIn: tx, lockTarget: profile.id }),
        strict: true,
        initial: profile,
        client: tx,
        ...(data.pinHash !== undefined ? { expectedPinHash: profile.pinHash } : {}),
      });
      // An addon or calendar address copied before this PIN would read past it.
      if (data.pinHash && result.status === "ok") await retireProfileLinks(tx, { id: profile.id });
      return result;
    });
    if (written.status === "missing") return reply.code(404).send({ error: "Profile not found" });
    if (written.status === "forbidden") return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
    if (written.status === "last_grown_up") return reply.code(409).send(LAST_GROWN_UP_RESPONSE);
    if (written.status === "conflict") {
      if (data.pinHash !== undefined) {
        return reply
          .code(409)
          .send({ error: "This profile changed while saving. Try again.", code: "profile_changed" });
      }
      return reply
        .code(409)
        .send({ error: "This profile's parental limits changed while saving. Try again.", code: "parental_limits_changed" });
    }
    // Strict mode writes all of `data` or nothing, and `data` isn't empty.
    const updated = written.profile!;
    invalidateProfileCache();

    // The PIN just changed (or was removed) — any outstanding lockout/attempt
    // count from the old PIN no longer applies.
    if (data.pinHash !== undefined) {
      await clearPinAttempts(profile.id);
      // Whoever was let in to help while it had another PIN, or none, asks again.
      if (data.pinHash) {
        await prisma.helpSession.updateMany({
          where: { profileId: profile.id, endedAt: null },
          data: { endedAt: new Date() },
        });
      }
      if (profile.accountId) {
        await recordAccountEvent(profile.accountId, data.pinHash === null ? "pin_removed" : "pin_changed", {
          request,
          detail: updated.name,
        });
      }
    }

    return { profile: toProfileView(updated) };
  });

  // A forgotten PIN. The admin clears it on a profile in their own account
  // after entering the account password again; anyone else, or a profile in
  // another account, is turned away. The operator's equivalent is
  // `fetch clear-pin` on the server (src/cli.ts).
  app.post<{ Params: { id: string }; Body: { password?: unknown } | undefined }>(
    "/profiles/:id/clear-pin",
    { ...withBody(["password"], idParamsSchema), config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const auth = request.auth;
      if (auth?.kind !== "session" || !auth.isAdmin) {
        return reply.code(403).send({ error: "Only the admin can clear a forgotten PIN", code: "admin_required" });
      }
      const profile = await findOwnedProfileRow(request, request.params.id);
      if (!profile) return reply.code(404).send({ error: "Profile not found" });
      if (!profile.pinHash) return reply.code(400).send({ error: "This profile has no PIN" });

      const account = await prisma.account.findUnique({ where: { id: auth.accountId } });
      if (!account) return reply.code(404).send({ error: "Account not found" });
      // The same lockout as signing in from this address, so this is no
      // faster a way to guess the password.
      const proof = await verifyOwnPassword(request, account, request.body?.password);
      if (!proof.ok) return reply.code(proof.status).send(proof.body);

      await clearProfilePin(profile.id);
      await recordAccountEvent(account.id, "pin_cleared", { request, detail: profile.name });
      const updated = await prisma.profile.findUniqueOrThrow({ where: { id: profile.id }, select: PROFILE_VIEW_SELECT });
      return { profile: toProfileView(updated) };
    }
  );

  // Replaces a profile's Stremio addon URL (#565). The URL's key is the only
  // credential Stremio has, so one that leaked stays good until it is replaced;
  // this retires it for this profile alone, rather than rotating `API_TOKEN`
  // and with it every profile's URL and every other credential. The old URL
  // answers 404 from the API and the addon service as soon as this returns.
  //
  // A PIN-protected profile needs its profile token or its PIN, like any other
  // change to it.
  app.post<{ Params: { id: string }; Body: { currentPin?: unknown } | undefined }>(
    "/profiles/:id/addon-url/rotate",
    {
      ...withBody(["currentPin"], idParamsSchema),
      preHandler: requireLinkHolder,
      config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const profile = await findOwnedProfileRow(request, request.params.id);
      if (!profile) return reply.code(404).send({ error: "Profile not found" });

      if (profile.pinHash && !hasValidProfileToken(request, profile)) {
        const check = await checkCurrentPin(request, profile, profile.pinHash, request.body?.currentPin);
        if (!check.ok) return reply.code(check.status).send(check.body);
      }

      const updated = await prisma.profile.update({
        where: { id: profile.id },
        data: { stremioKeyGeneration: { increment: 1 } },
        select: { id: true, name: true, accountId: true, stremioKeyGeneration: true },
      });
      // The profile cache carries the generation the signed-request check reads.
      invalidateProfileCache();
      if (updated.accountId) {
        await recordAccountEvent(updated.accountId, "addon_url_rotated", { request, detail: updated.name });
      }
      const urls: AddonUrlRotateResponse = stremioManifestFor(updated.id, updated.stremioKeyGeneration);
      return urls;
    }
  );

  // Which generation of a profile's Stremio key is current, for an add-on
  // service from before #637, which held `API_TOKEN` and checked signed
  // `/u/<profileId>/<key>/` URLs itself. Kept so an add-on image older than
  // this API still works; the current one asks `…/verify` below instead. To
  // anything else this route does not exist — the generation is half of what
  // derives the key.
  app.get<{ Params: { id: string } }>("/profiles/:id/addon-url/generation", SERVICE_BY_ID, async (request, reply) => {
    if (!isServiceRequest(request) || !UUID_V4_PATTERN.test(request.params.id)) {
      return reply.code(404).send({ error: "Not found" });
    }
    const profile = await prisma.profile.findUnique({
      where: { id: request.params.id },
      select: { stremioKeyGeneration: true },
    });
    if (!profile) return reply.code(404).send({ error: "Profile not found" });
    const body: StremioKeyGenerationResponse = { generation: profile.stremioKeyGeneration };
    return body;
  });

  // Whether a signed add-on URL's key is this profile's current one, for the
  // add-on service, which holds no `API_TOKEN` and so cannot derive the key
  // itself (#637). The key comes in the `x-fetch-stremio-profile-key` header,
  // never the path, so it stays out of access logs. A wrong key, a replaced
  // one and an unknown profile all answer the same `404`; to anything but the
  // add-on, the route does not exist.
  app.get<{ Params: { id: string } }>("/profiles/:id/addon-url/verify", SERVICE_BY_ID, async (request, reply) => {
    if (!isServiceRequest(request) || !UUID_V4_PATTERN.test(request.params.id)) {
      return reply.code(404).send({ error: "Not found" });
    }
    const profile = await prisma.profile.findUnique({
      where: { id: request.params.id },
      select: { id: true, stremioKeyGeneration: true },
    });
    if (!profile || !isSignedAddonRequestFor(request, profile)) return reply.code(404).send({ error: "Not found" });
    const body: StremioKeyGenerationResponse = { generation: profile.stremioKeyGeneration };
    return body;
  });

  // What deleting a profile takes with it, so the confirmation can say so in
  // numbers rather than "all of its data".
  app.get<{ Params: { id: string } }>("/profiles/:id/summary", BY_ID, async (request, reply) => {
    const profileId = request.params.id;
    const profile = await findOwnedProfileRow(request, profileId);
    if (!profile) return reply.code(404).send({ error: "Profile not found" });
    // What a locked profile holds is its own business until it is unlocked.
    if (profile.pinHash && !hasValidProfileToken(request, profile)) {
      return reply.code(401).send(TARGET_PROFILE_LOCKED_RESPONSE);
    }

    const [watchEvents, lists, listItems, playbackProgress, ratings, collections] = await Promise.all([
      prisma.watchEvent.count({ where: { profileId } }),
      prisma.list.count({ where: { profileId } }),
      prisma.listItem.count({ where: { list: { profileId } } }),
      prisma.playbackProgress.count({ where: { profileId } }),
      prisma.rating.count({ where: { profileId } }),
      peekProfileCollections(profileId),
    ]);

    return {
      watchEvents,
      lists,
      listItems,
      playbackProgress,
      ratings,
      collections: Array.isArray(collections?.collections) ? collections.collections.length : 0,
    };
  });

  app.delete<{ Params: { id: string }; Body: { currentPin?: unknown } | undefined }>("/profiles/:id", DELETE_OPTIONS, async (request, reply) => {
    const profile = await findOwnedProfileRow(request, request.params.id);
    if (!profile) return reply.code(404).send({ error: "Profile not found" });

    // An account always keeps at least one profile, so it always has somewhere
    // to land after signing in.
    const profileCount = await prisma.profile.count({ where: { accountId: profile.accountId } });
    if (profileCount === 1) {
      return reply.code(400).send({ error: "Cannot delete the last profile" });
    }
    // Nor its last grown-up while kids profiles remain: they could never
    // reach Settings, lift a limit or add a grown-up again (#980). Checked
    // here to answer before asking for a PIN, and again in the delete's own
    // transaction under the account lock, against a concurrent one.
    if (await isLastGrownUpProfile(profile)) {
      return reply.code(409).send(LAST_GROWN_UP_RESPONSE);
    }

    // Deleting a locked profile destroys everything it owns — every child model
    // cascades — so it needs at least the proof-of-PIN that changing that PIN
    // requires. Otherwise the household member the PIN is meant to keep out
    // could still wipe the profile, PIN and all, with the shared API token.
    //
    // An `x-profile-token` minted for *this* profile already proves the caller
    // cleared the PIN gate, so deleting the profile you are currently in does
    // not re-prompt; deleting someone else's locked profile needs its PIN.
    if (profile.pinHash && !hasValidProfileToken(request, profile)) {
      const check = await checkPin(request, profile, profile.pinHash, request.body?.currentPin, WRONG_CURRENT_PIN);
      if (!check.ok) return reply.code(check.status).send(check.body);
    }

    // Its connections cascade; their sync state in KV is removed beside it.
    const deleted = await prisma.$transaction(async (tx) => {
      await lockAccountForGrownUpCheck(tx, profile.accountId);
      // Read again under the locks: the row read above may have stopped being
      // a kids profile since (a grown-up turning kids mode off doesn't take the
      // account lock), and judged on that stale row a concurrent delete of the
      // other grown-up could leave only kids profiles. Locked so it can't change
      // between this read and the delete.
      const [current] = await tx.$queryRaw<{ isKidsProfile: boolean }[]>`
        SELECT "isKidsProfile" FROM "Profile" WHERE id = ${profile.id}::uuid FOR UPDATE`;
      if (!current) return "missing" as const;
      if (await isLastGrownUpProfile({ ...profile, isKidsProfile: current.isKidsProfile }, tx)) return false;
      await deleteProfileConnectionState(tx, [profile.id]);
      await tx.profile.delete({ where: { id: profile.id } });
      return true;
    });
    if (deleted === "missing") return reply.code(404).send({ error: "Profile not found" });
    if (!deleted) return reply.code(409).send(LAST_GROWN_UP_RESPONSE);
    resetTraktClient(profile.id);
    invalidateProfileCache();

    // Clean up any PIN attempt records for the deleted profile
    await clearPinAttempts(profile.id);

    return reply.code(204).send();
  });
};

export default profilesRoutes;
