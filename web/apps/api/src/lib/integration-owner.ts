import type { FastifyRequest } from "fastify";
import { accountScope } from "./request-auth.js";
import { findAdminAccountId } from "./sessions.js";
import { prisma } from "./prisma.js";
import { PROFILE_HEADER } from "./profile.js";
import { UUID_V4_PATTERN } from "./types.js";
import { type OutboundScope, PRIVATE_NETWORK_ALLOWED, PUBLIC_ONLY } from "./ssrf.js";
import { deleteSecretKv, readSecretKv, writeSecretKv } from "./secret-store.js";
import { invalidateKv, readKv } from "./kv.js";
import {
  accountOfOwner,
  AI_CONFIG_KEY,
  AI_IMAGE_CONFIG_KEY,
  AI_LAST_RECS_GENERATED_AT_KEY,
  type IntegrationOwner,
  LEGACY_OWNER,
  ownerKvKey,
} from "./owner-keys.js";

// The database half of lib/owner-keys.ts: who owns what, and moving and
// removing an owner's state. Re-exports the pure half, so callers import one
// module.
export * from "./owner-keys.js";

/** Whose account-level settings apply to a profile: the account it is in. */
export const accountOwnerForProfile = async (profileId: string): Promise<IntegrationOwner | null> => {
  const profile = await prisma.profile.findUnique({ where: { id: profileId }, select: { accountId: true } });
  if (!profile) return null;
  return profile.accountId ?? LEGACY_OWNER;
};

/**
 * Whose account-level settings a request manages: the signed-in account's (or
 * the paired TV's).
 *
 * `API_TOKEN` and the add-on service have no account of their own. When one
 * names a profile — the Stremio addon always does, for the install URL it is serving — the settings
 * are that profile's account's, so a friend's spoiler protection and region
 * follow their own profile rather than the admin's. Naming none, it acts as the
 * admin, as it does for webhooks.
 */
export const ownerForRequest = async (request: FastifyRequest): Promise<IntegrationOwner> => {
  const scope = accountScope(request);
  if (scope) return scope;
  if (request.auth?.kind === "token" || request.auth?.kind === "addon") {
    const headerValue = request.headers[PROFILE_HEADER];
    const profileId = request.profileId ?? (Array.isArray(headerValue) ? headerValue[0] : headerValue);
    if (profileId && UUID_V4_PATTERN.test(profileId)) {
      const owner = await accountOwnerForProfile(profileId);
      if (owner) return owner;
    }
  }
  return (await findAdminAccountId()) ?? LEGACY_OWNER;
};

/**
 * Where an owner's own outbound integrations (its AI provider, its profiles'
 * notification channels) may point. Only the admin's, and the pre-accounts
 * install's, may reach the private network the server is on.
 */
export const outboundScopeForOwner = async (owner: IntegrationOwner): Promise<OutboundScope> => {
  const accountId = accountOfOwner(owner);
  if (accountId === null) return PRIVATE_NETWORK_ALLOWED;
  const account = await prisma.account.findUnique({ where: { id: accountId }, select: { isAdmin: true } });
  return account?.isAdmin ? PRIVATE_NETWORK_ALLOWED : PUBLIC_ONLY;
};

/** The outbound scope for a profile's integrations: its account's. */
export const outboundScopeForProfile = async (profileId: string): Promise<OutboundScope> => {
  const owner = await accountOwnerForProfile(profileId);
  return owner ? outboundScopeForOwner(owner) : PUBLIC_ONLY;
};

/**
 * The outbound scope for an address this request brought to `profileId`. A
 * helper (Ask a helper) doesn't gain the reach of the account they are helping:
 * the private network is open only when both accounts may use it.
 */
export const outboundScopeForRequest = async (request: FastifyRequest, profileId: string): Promise<OutboundScope> => {
  const scope = await outboundScopeForProfile(profileId);
  if (!request.viaHelpGrantOnly || !scope.allowPrivateNetwork) return scope;
  const helper = accountScope(request);
  return helper ? outboundScopeForOwner(helper) : PUBLIC_ONLY;
};

// Plain values, moved to the admin's key as they are. The AI config is a
// credential, encrypted under its own key's name, so it is re-encrypted rather
// than renamed (`adoptLegacyAiConfig`).
const CLAIMABLE_KV_KEYS = [AI_LAST_RECS_GENERATED_AT_KEY];

// Region, spoiler protection and Discover's streaming services, per account
// (lib/settings.ts). Not claimed: the unsuffixed values stay as the default
// every account starts from.
const ACCOUNT_PREFERENCE_KV_KEYS = ["settings:region", "settings:spoilerProtection", "settings:streamingProviders"];

const OWNER_KV_KEYS = [...CLAIMABLE_KV_KEYS, AI_CONFIG_KEY, AI_IMAGE_CONFIG_KEY, ...ACCOUNT_PREFERENCE_KV_KEYS];

type Tx = Pick<typeof prisma, "kV">;

/**
 * Hands the pre-accounts AI recommendation state to the admin account. Run
 * when the admin is created, inside that transaction. (Trakt is per
 * profile, and the profiles themselves go to the admin.)
 */
export const claimLegacyIntegrations = async (tx: Tx, adminAccountId: string): Promise<void> => {
  for (const key of CLAIMABLE_KV_KEYS) {
    await tx.kV.updateMany({ where: { key }, data: { key: ownerKvKey(key, adminAccountId) } });
  }
};

/**
 * Moves the pre-accounts AI provider config to the admin account, once there
 * is one. Run after the admin is created and at startup, so an install whose
 * admin predates per-account AI picks it up too. Leaves the old row alone when
 * it can't be read (the startup secret sweep reports that).
 */
export const adoptLegacyAiConfig = async (): Promise<void> => {
  const adminId = await findAdminAccountId();
  if (!adminId) return;
  const legacy = await readSecretKv(AI_CONFIG_KEY);
  if (legacy === null) return;
  const target = ownerKvKey(AI_CONFIG_KEY, adminId);
  if ((await readKv(target)) === null) await writeSecretKv(target, legacy);
  await deleteSecretKv(AI_CONFIG_KEY);
};

/** Removes an account's own settings (AI provider, preferences), when the account goes. */
export const deleteOwnerIntegrations = async (tx: Tx, accountId: string): Promise<void> => {
  await tx.kV.deleteMany({
    where: { key: { in: OWNER_KV_KEYS.map((key) => ownerKvKey(key, accountId)) } },
  });
  // These are read through the KV cache.
  for (const key of [AI_CONFIG_KEY, AI_IMAGE_CONFIG_KEY, ...ACCOUNT_PREFERENCE_KV_KEYS]) invalidateKv(ownerKvKey(key, accountId));
};
