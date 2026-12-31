import type { Prisma } from "@prisma/client";
import type { FastifyRequest } from "fastify";
import { resolveKidsRulesWrite } from "./kids-rules.js";
import { accountScope } from "./request-auth.js";
import { findAdminAccountId } from "./sessions.js";
import { prisma } from "./prisma.js";
import { hasParentalAuthority, LAST_GROWN_UP_RESPONSE, PARENTAL_AUTHORITY_RESPONSE } from "./profile.js";
import { hashPin, isValidPinFormat, PIN_FORMAT_ERROR } from "./pin-hash.js";
import { parseProfileAttributes, PROFILE_VIEW_SELECT, type ProfileRow } from "./profile-view.js";

/** Longer than any name the pickers show in full. */
export const MAX_PROFILE_NAME = 80;
export const PROFILE_NAME_ERROR = `name must be at most ${MAX_PROFILE_NAME} characters`;
/** Far more than a household has; it only stops an account from filling the database with them. */
export const MAX_PROFILES_PER_ACCOUNT = 200;
export const TOO_MANY_PROFILES_RESPONSE = {
  error: `An account can have at most ${MAX_PROFILES_PER_ACCOUNT} profiles`,
  code: "too_many_profiles",
} as const;

export type CreateProfileOutcome =
  | { ok: true; profile: ProfileRow }
  | { ok: false; status: 400 | 403 | 409; body: { error: string; code?: string } };

/**
 * Adds a profile to the caller's account: the rules `POST /profiles` applies,
 * shared with the account import, which creates the profiles a backup names
 * that the account hasn't got.
 *
 * `body` is what `POST /profiles` takes: `name`, an optional `pin`, and the
 * appearance and parental attributes `parseProfileAttributes` reads. Adding a
 * profile takes parental authority (a kids profile adding an unrestricted one
 * would step around its own limits), and a kids profile needs a grown-up
 * beside it (#980).
 *
 * Given `client`, the profile is created in that transaction. The caller
 * invalidates the profile cache once the profile is committed.
 */
export const createProfileForRequest = async (
  request: FastifyRequest,
  body: unknown,
  client: Prisma.TransactionClient = prisma
): Promise<CreateProfileOutcome> => {
  if (!body || typeof body !== "object") return { ok: false, status: 400, body: { error: "name is required" } };

  const fields = body as { name?: unknown; pin?: unknown };
  if (typeof fields.name !== "string" || !fields.name.trim()) {
    return { ok: false, status: 400, body: { error: "name is required" } };
  }

  if (fields.pin !== undefined && (typeof fields.pin !== "string" || !fields.pin.trim())) {
    return { ok: false, status: 400, body: { error: "pin must be a non-empty string when provided" } };
  }

  const name = fields.name.trim();
  if (name.length > MAX_PROFILE_NAME) return { ok: false, status: 400, body: { error: PROFILE_NAME_ERROR } };
  const pin = typeof fields.pin === "string" ? fields.pin.trim() : undefined;
  if (pin !== undefined && !isValidPinFormat(pin)) {
    return { ok: false, status: 400, body: { error: PIN_FORMAT_ERROR } };
  }
  const attributes = parseProfileAttributes(body);
  if (!attributes.ok) return { ok: false, status: 400, body: { error: attributes.error } };
  // A kids profile adding an unrestricted profile would step around its own
  // limits, so adding one takes the same authority as loosening them.
  if (!(await hasParentalAuthority(request, client))) {
    return { ok: false, status: 403, body: { ...PARENTAL_AUTHORITY_RESPONSE } };
  }
  const kidsRules = attributes.kidsRules ? resolveKidsRulesWrite(null, attributes.kidsRules) : null;
  if (kidsRules && !kidsRules.ok) return { ok: false, status: 400, body: { error: kidsRules.error } };
  const pinHash = pin ? await hashPin(pin) : null;

  // A profile made with API_TOKEN goes to the admin, who is the operator.
  // Asked through `client`, so an import holding a transaction (perhaps the
  // pool's only connection) doesn't wait on another one.
  const accountId = accountScope(request) ?? (await findAdminAccountId(client));
  if ((await client.profile.count({ where: { accountId } })) >= MAX_PROFILES_PER_ACCOUNT) {
    return { ok: false, status: 409, body: { ...TOO_MANY_PROFILES_RESPONSE } };
  }
  // A kids profile needs a grown-up beside it to manage it (#980): an
  // account whose profiles are all kids profiles can't open Settings.
  if (attributes.data.isKidsProfile === true) {
    const grownUps = await client.profile.count({ where: { accountId, isKidsProfile: false } });
    if (grownUps === 0) return { ok: false, status: 409, body: { ...LAST_GROWN_UP_RESPONSE } };
  }
  const profile = await client.profile.create({
    data: { name, pinHash, accountId, ...attributes.data, ...(kidsRules?.ok ? kidsRules.data : {}) },
    select: PROFILE_VIEW_SELECT,
  });
  return { ok: true, profile };
};
