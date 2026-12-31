import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { Prisma } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { MAX_PROFILE_NAME, MAX_PROFILES_PER_ACCOUNT, TOO_MANY_PROFILES_RESPONSE } from "../lib/profile-create.js";
import { requireOwnerToken } from "../lib/auth.js";
import { accountScope } from "../lib/request-auth.js";
import { findAdminAccountId } from "../lib/sessions.js";
import {
  formatPairingCode,
  generateDeviceToken,
  generatePairingCode,
  generatePollSecret,
  hashPairingCheck,
  hashSecret,
  invalidateDeviceCache,
  signOutDevices,
  normalizePairingCode,
  PAIRING_CHECK_LENGTH,
  PAIRING_CODE_LENGTH,
} from "../lib/device-token.js";
import {
  findSlotProfileId,
  listDeviceProfiles,
  MAX_DEVICE_PROFILE_SLOTS,
  PRIMARY_SLOT,
  type SlottedProfile,
} from "../lib/device-slots.js";
import { parseProfileAttributes, PROFILE_VIEW_SELECT, toProfileView } from "../lib/profile-view.js";
import { toDeviceSyncView, toDeviceView } from "../lib/device-view.js";
import { resolveKidsRulesWrite } from "../lib/kids-rules.js";
import {
  hasParentalAuthority,
  invalidateProfileCache,
  LAST_GROWN_UP_RESPONSE,
  lockAccountForGrownUpCheck,
  mayEditProfile,
  PARENTAL_AUTHORITY_RESPONSE,
  PROFILE_LOCKED_RESPONSE,
} from "../lib/profile.js";
import { writeProfileGuarded } from "../lib/parental-write.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { addressKey } from "../lib/address-key.js";
import { recordAccountEvent } from "../lib/account-events.js";
import { refuseWithoutPassword } from "../lib/own-password.js";
import { MIN_TV_APP } from "../lib/version.js";
import {
  claimThroughHub,
  isLoopbackAddress,
  PairingHubUnavailableError,
  parsePublicAddress,
} from "../lib/pairing-hub.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireDevice } from "../lib/device-gate.js";
import { stringParams, optionalBody, parsedFields } from "../lib/request-schema.js";

/** How long a code shown on the TV can be confirmed for. */
export const PAIRING_TTL_MS = 5 * 60 * 1000;
/** How often the TV is told to poll. */
const POLL_INTERVAL_SEC = 3;
/**
 * Unconfirmed pairings allowed at once. Starting one needs no credential, so
 * without a ceiling the table is something anyone on the network can fill.
 * The rows are tiny, so the global ceiling is generous; the per-address one is
 * what stops a single host from holding every slot and locking real TVs out.
 */
const MAX_PENDING_PAIRINGS = 200;
/** Unconfirmed pairings one client address may hold at once. */
const MAX_PENDING_PAIRINGS_PER_IP = 3;
const PAIRING_START_LOCK = "device_pairing_start";
const MAX_DEVICE_NAME_LENGTH = 80;
const PAIRING_SECRET_HEADER = "x-pairing-secret";
/** The characters the TV added to a hub's code itself (`lib/pairing-hub.ts`). */
const PAIRING_CHECK_HEADER = "x-pairing-check";

const headerText = (request: FastifyRequest, name: string): string | undefined => {
  const header = request.headers[name];
  return (Array.isArray(header) ? header[0] : header)?.trim();
};

/**
 * Where the website is, so the TV's QR code can open its confirm page with the
 * code filled in. The TV talks to the API, which is usually on another port, so
 * it can't work this out itself. Unset means the TV shows the code alone.
 */
const WEB_PUBLIC = (process.env.FETCH_WEB_PUBLIC ?? process.env.WEB_PUBLIC_BASE)?.trim().replace(/\/+$/, "");

/** Where this API is, as a TV should reach it; only a fallback, since compose fills it with an example IP. */
const apiPublic = (): string | undefined => process.env.FETCH_API_PUBLIC?.trim().replace(/\/+$/, "");

export const pairingConfirmUrl = (code: string): string | null =>
  WEB_PUBLIC ? `${WEB_PUBLIC}/pair?code=${encodeURIComponent(code)}` : null;

const deviceNameFrom = (raw: unknown, fallback: string): string => {
  if (typeof raw !== "string") return fallback;
  const trimmed = raw.trim().slice(0, MAX_DEVICE_NAME_LENGTH);
  return trimmed || fallback;
};

type DeviceRow = Prisma.DeviceGetPayload<{ include: { profileSlots: { include: { profile: { select: { name: true } } } } } }>;

/**
 * What the website's device list shows: the device, the build it runs, how its
 * last sync went, the profiles on it, and the one it last said it was using.
 */
const toDeviceDetailView = (device: DeviceRow, profileNames: Map<string, string>) => ({
  ...toDeviceView(device),
  // #1050: the one device list also warns about a TV too old to sync (#639),
  // with the minimum from /sync/overview so the copy can say which version.
  ...toDeviceSyncView(device),
  currentProfile:
    device.lastProfileId && profileNames.has(device.lastProfileId)
      ? { id: device.lastProfileId, name: profileNames.get(device.lastProfileId)! }
      : null,
  profiles: [...device.profileSlots]
    .sort((a, b) => a.slot - b.slot)
    .map((slot) => ({ id: slot.profileId, name: slot.profile.name, slot: slot.slot })),
});

const toSlottedView = ({ slot, profile }: SlottedProfile) => ({
  slot,
  isPrimary: slot === PRIMARY_SLOT,
  ...toProfileView(profile),
});

const parseSlot = (raw: string): number | null => {
  const slot = Number(raw);
  return Number.isInteger(slot) && slot >= 1 && slot <= MAX_DEVICE_PROFILE_SLOTS ? slot : null;
};

const NOT_FOUND_MESSAGE = "That code is wrong or has expired. Check the TV for a new one.";

/**
 * Confirms a code the TV got from the pairing hub (`lib/pairing-hub.ts`): claims
 * it there with this website's address, then stores a pairing that is already
 * confirmed and whose poll secret is the TV's handoff secret, so the TV's next
 * `/devices/pair/poll` here, with that secret, collects its token as usual.
 *
 * The address comes from the browser confirming, which knows where it reached
 * this API and website: `FETCH_API_PUBLIC` and `FETCH_WEB_PUBLIC` used to
 * default to an example IP and may still be stale in an old `.env`, so they are
 * only used when the browser's is a loopback address.
 *
 * `check` is the four characters the TV added to the code. A TV from before it
 * did shows eight, and is let in without them only when the person says that is
 * all it shows: assuming so would let the hub in on a newer TV's behalf.
 */
type ConfirmBody = { currentPassword?: unknown; code?: unknown; name?: unknown; apiBase?: unknown; webBase?: unknown; shortCode?: unknown };

const SIGNED_OUT = { error: "Sign in again" };

/**
 * Stores a confirmation, unless this browser was signed out while its password
 * was being checked: changing the password drops confirmed pairings, and one
 * stored just after would sign a TV in all the same. The account's row is locked
 * so the two can't cross. False when it was signed out.
 */
const confirmWhileSignedIn = (request: FastifyRequest, write: (tx: Prisma.TransactionClient) => Promise<unknown>): Promise<boolean> =>
  prisma.$transaction(async (tx) => {
    if (request.auth?.kind === "session") {
      const { accountId, sessionId } = request.auth;
      await tx.$executeRaw`SELECT id FROM "Account" WHERE id = ${accountId}::uuid FOR NO KEY UPDATE`;
      if ((await tx.session.count({ where: { id: sessionId, accountId } })) === 0) return false;
    }
    await write(tx);
    return true;
  });

const confirmThroughHub = async (
  request: FastifyRequest,
  reply: FastifyReply,
  code: string,
  check: string | null,
  body: ConfirmBody
) => {
  const fromBrowser = (raw: unknown, fallback: string | undefined) => {
    const parsed = parsePublicAddress(raw);
    if (parsed && !isLoopbackAddress(parsed)) return parsed;
    return parsePublicAddress(fallback) ?? parsed;
  };
  const api = fromBrowser(body.apiBase, apiPublic());
  const web = fromBrowser(body.webBase, WEB_PUBLIC);
  if (!api) return reply.code(404).send({ error: NOT_FOUND_MESSAGE });
  // Checked before claiming, which uses the code up: a TV told "localhost" would try
  // itself, never finish, and be left with a code nobody can confirm again.
  if (isLoopbackAddress(api)) {
    return reply.code(422).send({
      error:
        "This website was opened at localhost, which the TV can't reach. Open it at the address other devices use, or set FETCH_API_PUBLIC on the server.",
      code: "pairing_address_loopback",
    });
  }

  // Before claiming too, for the same reason.
  if (check === null && body.shortCode !== true) {
    return reply.code(422).send({
      error: `Type all ${PAIRING_CODE_LENGTH + PAIRING_CHECK_LENGTH} characters the TV or computer shows.`,
      code: "pairing_check_needed",
    });
  }

  let claim;
  try {
    claim = await claimThroughHub(code, { api, web });
  } catch (error) {
    if (!(error instanceof PairingHubUnavailableError)) throw error;
    request.log.warn({ err: error }, "pairing hub claim failed");
    return reply.code(502).send({
      error: "Couldn't reach the pairing hub to find that TV. Check this server's internet connection and try again.",
      code: "pairing_hub_unavailable",
    });
  }
  if (!claim || claim.status === "not_found") return reply.code(404).send({ error: NOT_FOUND_MESSAGE });
  if (claim.status === "taken") return reply.code(409).send({ error: "That code has already been confirmed." });

  const now = new Date();
  const deviceName = deviceNameFrom(body.name, deviceNameFrom(claim.name, "TV"));
  const accountId = accountScope(request) ?? (await findAdminAccountId());
  // An expired local pairing may still hold the same code.
  await prisma.devicePairing.deleteMany({ where: { expiresAt: { lte: now } } });
  try {
    const stored = await confirmWhileSignedIn(request, (tx) =>
      tx.devicePairing.create({
        data: {
          code,
          pollSecretHash: claim.handoffHash,
          checkHash: check === null ? null : hashPairingCheck(claim.handoffHash, check),
          deviceName,
          requesterIp: null,
          expiresAt: new Date(now.getTime() + PAIRING_TTL_MS),
          confirmedAt: now,
          accountId,
        },
      })
    );
    if (!stored) return reply.code(401).send(SIGNED_OUT);
  } catch (error) {
    if (isUniqueConstraintError(error)) {
      return reply.code(409).send({ error: "That code has already been confirmed." });
    }
    throw error;
  }
  // The TV asks before signing in there, so the person can be told what it should say.
  return { deviceName, ...(check === null ? {} : { acceptAddress: api }) };
};

const devicesRoutes: FastifyPluginAsync = async (app) => {
  // ─── Pairing ───
  //
  // No body schemas on the pairing routes or the TV's profile push: a TV and a
  // pairing page are the callers, a missing or odd name falls back to a
  // default rather than being refused, and the code's one sentence covers
  // every way of mistyping it.

  app.post<{ Body: { name?: unknown } | undefined }>(
    "/devices/pair/start",
    { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const body = request.body ?? {};
      const now = new Date();
      await prisma.devicePairing.deleteMany({ where: { expiresAt: { lte: now } } });

      const requesterIp = addressKey(request.ip);
      const pollSecret = generatePollSecret();
      const expiresAt = new Date(now.getTime() + PAIRING_TTL_MS);
      // A collision on an eight-character code is vanishingly rare, but the
      // unique index is what decides, so a clash is retried rather than a 500.
      for (let attempt = 0; attempt < 5; attempt += 1) {
        const code = generatePairingCode();
        let refusal: string | null;
        try {
          refusal = await prisma.$transaction(async (tx) => {
            // Counted and stored one request at a time, so many at once can't
            // all find room under a limit that has one place left.
            await tx.$executeRaw`SELECT pg_advisory_xact_lock(hashtext(${PAIRING_START_LOCK}))`;
            // Unconfirmed only: a confirmed code is just waiting for its TV's next poll.
            if ((await tx.devicePairing.count({ where: { requesterIp, confirmedAt: null } })) >= MAX_PENDING_PAIRINGS_PER_IP) {
              return "Too many pairings in progress from this device. Try again in a few minutes.";
            }
            if ((await tx.devicePairing.count({ where: { confirmedAt: null } })) >= MAX_PENDING_PAIRINGS) {
              return "Too many pairings in progress. Try again in a few minutes.";
            }
            await tx.devicePairing.create({
              data: {
                code,
                pollSecretHash: hashSecret(pollSecret),
                deviceName: deviceNameFrom(body.name, "TV"),
                requesterIp,
                expiresAt,
              },
            });
            return null;
          });
        } catch (error) {
          if (isUniqueConstraintError(error)) continue;
          throw error;
        }
        if (refusal !== null) return reply.code(429).send({ error: refusal });
        return reply.code(201).send({
          code: formatPairingCode(code),
          confirmUrl: pairingConfirmUrl(formatPairingCode(code)),
          pollSecret,
          expiresAt: expiresAt.toISOString(),
          intervalSec: POLL_INTERVAL_SEC,
        });
      }
      return reply.code(503).send({ error: "Could not allocate a pairing code. Try again." });
    }
  );

  app.post<{ Body: ConfirmBody | undefined }>(
    "/devices/pair/confirm",
    { preHandler: requireOwnerToken, config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const body = request.body ?? {};
      const typed = typeof body.code === "string" ? normalizePairingCode(body.code) : "";
      const withCheck = typed.length === PAIRING_CODE_LENGTH + PAIRING_CHECK_LENGTH;
      if (typed.length !== PAIRING_CODE_LENGTH && !withCheck) {
        return reply
          .code(400)
          .send({ error: `code must be ${PAIRING_CODE_LENGTH} or ${PAIRING_CODE_LENGTH + PAIRING_CHECK_LENGTH} letters and digits` });
      }

      // The TV stays signed in after this browser is signed out, so it takes the
      // password; and before the code is looked at, so a refusal uses none up.
      const refused = await refuseWithoutPassword(request, body.currentPassword);
      if (refused) return reply.code(refused.status).send(refused.body);

      if (withCheck) {
        // Only a TV with a code from the pairing hub adds the last four.
        return confirmThroughHub(request, reply, typed.slice(0, PAIRING_CODE_LENGTH), typed.slice(PAIRING_CODE_LENGTH), body);
      }
      const code = typed;

      const pairing = await prisma.devicePairing.findUnique({ where: { code } });
      // Unknown and expired answer alike, so the response says nothing about
      // which codes have ever existed.
      if (!pairing || pairing.expiresAt.getTime() <= Date.now()) {
        // Not one of this website's codes: most likely one a TV got from the
        // pairing hub, because it was never told this website's address.
        return confirmThroughHub(request, reply, code, null, body);
      }
      if (pairing.confirmedAt) {
        return reply.code(409).send({ error: "That code has already been confirmed." });
      }

      const deviceName = deviceNameFrom(body.name, pairing.deviceName);
      // The TV becomes part of whoever confirmed it, and sees their profiles.
      // Confirmed with API_TOKEN, it is the admin's.
      const accountId = accountScope(request) ?? (await findAdminAccountId());
      const stored = await confirmWhileSignedIn(request, (tx) =>
        tx.devicePairing.update({
          where: { id: pairing.id },
          data: { confirmedAt: new Date(), deviceName, accountId },
        })
      );
      if (!stored) return reply.code(401).send(SIGNED_OUT);
      return { deviceName };
    }
  );

  app.get(
    "/devices/pair/poll",
    { config: { rateLimit: { max: 40, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const secret = headerText(request, PAIRING_SECRET_HEADER);
      if (!secret) return reply.code(400).send({ error: `${PAIRING_SECRET_HEADER} header is required` });

      const pollSecretHash = hashSecret(secret);
      const pairing = await prisma.devicePairing.findUnique({ where: { pollSecretHash } });
      if (!pairing || pairing.expiresAt.getTime() <= Date.now()) {
        return reply.code(404).send({ status: "expired", error: "This pairing code has expired." });
      }
      if (!pairing.confirmedAt) {
        return reply.code(202).send({ status: "pending", expiresAt: pairing.expiresAt.toISOString() });
      }

      // Claim and create in one transaction: the delete only succeeds for one
      // poller, so a confirmed code yields exactly one device token.
      const token = generateDeviceToken();
      const device = await prisma.$transaction(async (tx) => {
        const [claimed] = await tx.$queryRaw<{ accountId: string | null }[]>`
          DELETE FROM "DevicePairing" WHERE id = ${pairing.id}::uuid AND "confirmedAt" IS NOT NULL RETURNING "accountId"`;
        if (!claimed) return null;
        // After the delete, so a wrong check uses the pairing up: one try each,
        // however many polls are sent at once.
        if (pairing.checkHash) {
          const check = normalizePairingCode(headerText(request, PAIRING_CHECK_HEADER) ?? "");
          if (hashPairingCheck(pollSecretHash, check) !== pairing.checkHash) {
            request.log.warn({ device: pairing.deviceName }, "Refused a pairing whose last four characters were wrong or missing");
            return null;
          }
        }
        return tx.device.create({
          data: {
            name: pairing.deviceName,
            tokenHash: hashSecret(token),
            lastSeenAt: new Date(),
            // From the row just deleted, not the one read above: creating the
            // first account gives it the pairings made before it, and a TV
            // left without one would see every profile.
            accountId: claimed.accountId ?? (await findAdminAccountId(tx)),
          },
        });
      });
      if (!device) return reply.code(404).send({ status: "expired", error: "This pairing code has expired." });
      // Recorded from the TV's own request, so the activity log shows the
      // address the TV signed in from.
      if (device.accountId) await recordAccountEvent(device.accountId, "tv_paired", { request, detail: device.name });

      return { status: "approved", token, device: toDeviceView(device) };
    }
  );

  // ─── Managing devices (website) ───

  // Each account sees and manages only the TVs it paired; API_TOKEN sees every one.
  // `:id` is checked in the handler, after the owner check.
  const OWNER_BY_ID = { preHandler: requireOwnerToken, schema: { params: stringParams("id") } };

  const ownedDeviceWhere = (request: FastifyRequest, id?: string) => {
    const scope = accountScope(request);
    return { ...(id ? { id } : {}), ...(scope ? { accountId: scope } : {}) };
  };

  app.get("/devices", { preHandler: requireOwnerToken }, async (request) => {
    const devices = await prisma.device.findMany({
      where: ownedDeviceWhere(request),
      orderBy: { createdAt: "asc" },
      include: { profileSlots: { include: { profile: { select: { name: true } } } } },
    });
    const currentIds = [...new Set(devices.flatMap((device) => (device.lastProfileId ? [device.lastProfileId] : [])))];
    const named = currentIds.length
      ? await prisma.profile.findMany({ where: { id: { in: currentIds } }, select: { id: true, name: true } })
      : [];
    const profileNames = new Map(named.map((profile) => [profile.id, profile.name]));
    // #1050: minTvApp alongside the rows, as /sync/overview sends it, so the
    // website's one device list can warn without a second call.
    return { devices: devices.map((device) => toDeviceDetailView(device, profileNames)), minTvApp: MIN_TV_APP };
  });

  // Signs out every TV this account paired (API_TOKEN: every TV).
  app.delete("/devices", { preHandler: requireOwnerToken }, async (request) => {
    const accountId = accountScope(request);
    const count = await prisma.$transaction((tx) => signOutDevices(tx, accountId));
    invalidateDeviceCache();
    if (accountId && count > 0) {
      await recordAccountEvent(accountId, "tv_signed_out", { request, detail: count === 1 ? "1 TV" : `All ${count} TVs` });
    }
    return { count };
  });

  app.patch<{ Params: { id: string }; Body: { name?: unknown } | undefined }>(
    "/devices/:id",
    // The website's rename. The name keeps its own check and sentence.
    { ...optionalBody(parsedFields("name"), { params: stringParams("id") }), preHandler: requireOwnerToken },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      const body = request.body ?? {};
      if (typeof body.name !== "string" || !body.name.trim()) {
        return reply.code(400).send({ error: "name is required" });
      }
      const existing = await prisma.device.findFirst({ where: ownedDeviceWhere(request, request.params.id) });
      if (!existing) return reply.code(404).send({ error: "Device not found" });
      const device = await prisma.device.update({
        where: { id: existing.id },
        data: { name: deviceNameFrom(body.name, existing.name) },
      });
      invalidateDeviceCache();
      return { device: toDeviceView(device) };
    }
  );

  app.delete<{ Params: { id: string } }>(
    "/devices/:id",
    OWNER_BY_ID,
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(400).send({ error: "id must be a valid UUID" });
      const existing = await prisma.device.findFirst({
        where: ownedDeviceWhere(request, request.params.id),
        select: { name: true, accountId: true },
      });
      const { count } = await prisma.device.deleteMany({ where: ownedDeviceWhere(request, request.params.id) });
      // Cleared whether or not a row went, so the device's next request is
      // looked up again and answered 401 rather than served from the cache.
      invalidateDeviceCache();
      if (count === 0) return reply.code(404).send({ error: "Device not found" });
      if (existing?.accountId) {
        await recordAccountEvent(existing.accountId, "tv_signed_out", { request, detail: existing.name });
      }
      return reply.code(204).send();
    }
  );

  // ─── The device itself ───

  app.get("/devices/me", { preHandler: requireDevice }, async (request, reply) => {
    const device = await prisma.device.findUnique({ where: { id: request.deviceId! } });
    if (!device) return reply.code(401).header("WWW-Authenticate", "Bearer").send({ error: "Unauthorized" });
    return { device: toDeviceView(device) };
  });

  app.get("/devices/me/profiles", { preHandler: requireDevice }, async (request) => {
    const profiles = await listDeviceProfiles(request.deviceId!, accountScope(request));
    return { profiles: profiles.map(toSlottedView), maxProfiles: MAX_DEVICE_PROFILE_SLOTS };
  });

  // Creates or updates the profile in a slot, from the TV's profile editor.
  // A PIN is never sent here: PINs are set on the website and verified by
  // `POST /profiles/:id/verify`, so the TV never holds a hash it could leak.
  app.put<{ Params: { slot: string }; Body: { name?: unknown } | undefined }>(
    "/devices/me/profiles/:slot",
    // The TV shows the slot message, so the range stays checked by hand.
    { preHandler: requireDevice, schema: { params: stringParams("slot") } },
    async (request, reply) => {
      const slot = parseSlot(request.params.slot);
      if (slot === null) {
        return reply.code(400).send({ error: `slot must be between 1 and ${MAX_DEVICE_PROFILE_SLOTS}` });
      }
      const body = request.body ?? {};
      const attributes = parseProfileAttributes(body);
      if (!attributes.ok) return reply.code(400).send({ error: attributes.error });
      if (body.name !== undefined && (typeof body.name !== "string" || !body.name.trim())) {
        return reply.code(400).send({ error: "name must be a non-empty string when provided" });
      }
      // Cut, not refused: a TV pushes its whole list, and one long name
      // shouldn't stop the rest of it.
      const name = typeof body.name === "string" ? body.name.trim().slice(0, MAX_PROFILE_NAME).trim() : undefined;

      const deviceId = request.deviceId!;
      const accountId = accountScope(request);
      const slotted = await findSlotProfileId(deviceId, slot);
      // A slot only ever points at this device's own account's profiles; this
      // is the guard for a row that somehow doesn't.
      const profileId =
        slotted && (await prisma.profile.count({ where: { id: slotted, ...(accountId ? { accountId } : {}) } }))
          ? slotted
          : null;
      let current = profileId
        ? await prisma.profile.findUnique({ where: { id: profileId }, select: PROFILE_VIEW_SELECT })
        : null;

      // The website profile the TV believes is in this slot (#1521): its id, or null for a
      // profile made on the TV. A TV that doesn't send it gets the answer it always had.
      // Slots are per device, so the slot can change hands while the TV is off: a profile
      // deleted here and another created takes its slot.
      const expected = parseExpectedProfileId(body);
      if (expected !== undefined && expected !== (current?.id ?? null)) {
        if (expected !== null) {
          // An edit of a profile that has left this slot: applying it would rename the
          // profile that is there now, or bring back one deleted here.
          return reply.code(409).send(SLOT_CHANGED_RESPONSE);
        }
        if (current && !sameProfileName(current.name, name)) {
          // A profile made on the TV while another came into this slot here. The other one
          // leaves the slot, not its name: this TV has never shown it, and the next read of
          // the TV's profiles gives it a free slot.
          await prisma.deviceProfileSlot.deleteMany({ where: { deviceId, slot, profileId: current.id } });
          current = null;
        }
        // Otherwise a retried create whose answer was lost, now in the slot: it is updated.
      }
      if (current) {
        // A TV pushes its whole profile list, so a change it may not make
        // shouldn't fail the push: the change is left out and what is stored
        // comes back in the answer. The checks are the ones `PATCH
        // /profiles/:id` makes, through the same helpers.
        //
        // A PIN-protected profile changes only for whoever unlocked it, so the
        // TV sends that profile's token once the PIN has been entered there:
        // as `x-target-profile-token`, since `x-profile-token` belongs to the
        // profile in use on the TV (`x-profile-id`), which may be another.
        if (!mayEditProfile(request, current)) {
          return {
            profile: toSlottedView({ slot, profile: current }),
            applied: false,
            code: PROFILE_LOCKED_RESPONSE.code,
          };
        }
        // Kids rules settle by when they changed: a TV that was offline while
        // they were changed elsewhere sends older ones, which are kept out.
        // Like a loosened limit, they're left out when the profile in use on
        // the TV is a kids profile.
        let kidsRulesData = {};
        if (attributes.kidsRules && (await hasParentalAuthority(request))) {
          const kidsRules = resolveKidsRulesWrite(current, attributes.kidsRules);
          if (!kidsRules.ok) return reply.code(400).send({ error: kidsRules.error });
          kidsRulesData = kidsRules.data ?? {};
        }
        // A loosening this request has no authority for is left out the same
        // way. (The TV only ever tightens on a pull, so it keeps its own
        // setting; the website is where a grown-up lifts a limit.) The check
        // and the write are one step, so a grown-up tightening the limits
        // meanwhile can't be undone by the push; if they keep changing, the
        // parental fields are skipped and the name and picture still sync.
        // In a transaction, so the account lock the last-grown-up check takes
        // (#980) holds until the write commits, and authority is asked under
        // the same locks as on PATCH /profiles/:id.
        const written = await prisma.$transaction((tx) =>
          writeProfileGuarded(
            current.id,
            { ...attributes.data, ...kidsRulesData, ...(name ? { name } : {}) },
            {
              checkAuthority: () => hasParentalAuthority(request, tx, { lockIn: tx, lockTarget: current.id }),
              initial: current,
              client: tx,
            }
          )
        );
        if (written.status !== "ok") return reply.code(404).send({ error: "Profile not found" });
        const profile = written.profile ?? current;
        invalidateProfileCache();
        return { profile: toSlottedView({ slot, profile }) };
      }

      if (!name) return reply.code(400).send({ error: "name is required to create a profile" });
      // As `POST /profiles`: a kids profile adding an unrestricted one would
      // step around its own limits. The TV names the profile in use on it
      // (`x-profile-id`, with its token if it has a PIN).
      if (!(await hasParentalAuthority(request))) {
        return reply.code(403).send(PARENTAL_AUTHORITY_RESPONSE);
      }
      const kidsRules = attributes.kidsRules ? resolveKidsRulesWrite(null, attributes.kidsRules) : null;
      if (kidsRules && !kidsRules.ok) return reply.code(400).send({ error: kidsRules.error });
      if ((await prisma.profile.count({ where: { accountId } })) >= MAX_PROFILES_PER_ACCOUNT) {
        return reply.code(409).send(TOO_MANY_PROFILES_RESPONSE);
      }
      const profile = await prisma.$transaction(async (tx) => {
        // As `POST /profiles`: a kids profile needs a grown-up beside it (#980).
        if (attributes.data.isKidsProfile === true) {
          await lockAccountForGrownUpCheck(tx, accountId);
          const grownUps = await tx.profile.count({ where: { accountId, isKidsProfile: false } });
          if (grownUps === 0) return null;
        }
        const created = await tx.profile.create({
          data: { name, accountId, ...attributes.data, ...(kidsRules?.ok ? kidsRules.data : {}) },
          select: PROFILE_VIEW_SELECT,
        });
        await tx.deviceProfileSlot.create({ data: { deviceId, slot, profileId: created.id } });
        return created;
      });
      if (!profile) return reply.code(409).send(LAST_GROWN_UP_RESPONSE);
      invalidateProfileCache();
      return reply.code(201).send({ profile: toSlottedView({ slot, profile }) });
    }
  );
};

/**
 * Answers a profile push for a slot whose profile isn't the one the TV meant (#1521). The TV
 * drops that change and takes the slot's profile from its next read.
 */
export const SLOT_CHANGED_RESPONSE = {
  error: "This slot holds a different profile now",
  code: "slot_changed",
} as const;

/** `expectedProfileId` from a profile push: undefined when absent, null for a new profile. */
const parseExpectedProfileId = (body: unknown): string | null | undefined => {
  if (!body || typeof body !== "object" || !("expectedProfileId" in body)) return undefined;
  const value = (body as { expectedProfileId?: unknown }).expectedProfileId;
  return typeof value === "string" && value.trim() ? value.trim() : null;
};

const sameProfileName = (a: string, b: string | undefined) =>
  b !== undefined && a.trim().toLowerCase() === b.trim().toLowerCase();

export default devicesRoutes;
