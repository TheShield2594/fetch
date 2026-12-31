// web-push 4 is ESM with named exports only; a default import crashes the API at startup.
import * as webpush from "web-push";
import { prisma } from "./prisma.js";
import { invalidateKv, readKv } from "./kv.js";
import { decryptSecret, encryptSecret, kvSecretContext } from "./secret-box.js";
import { readSecretKv } from "./secret-store.js";
import { isUniqueConstraintError } from "./prisma-tolerant.js";
import { pushAgent, validatePushEndpoint } from "./ssrf.js";

export const VAPID_KEYS_KV = "push:vapidKeys";
const VAPID_SUBJECT = process.env.VAPID_SUBJECT ?? "mailto:admin@fetch.local";

let configured: { publicKey: string } | null = null;

// A stored keypair that won't decrypt is the one case where falling back to
// "generate a new one" would be worse than failing: the public half is what
// every existing browser subscription was created against, so replacing it
// silently unsubscribes every device with no sign anything went wrong. Refuse
// loudly instead — the row is still there if the old API_TOKEN turns up.
const UNREADABLE_VAPID =
  "Stored VAPID keys could not be decrypted — the encryption key (FETCH_SECRET_KEY or API_TOKEN) has changed since they were saved. " +
  "Restore the previous API_TOKEN, or delete the push:vapidKeys row to generate a new keypair " +
  "(which requires every browser to re-subscribe).";

// VAPID keys identify this server to push services and never change once
// subscriptions exist against them, so generate one keypair on first use
// and persist it in KV rather than requiring it as deployment config.
// Both halves are stored as a single JSON row so concurrent first calls
// can't interleave and end up with a mismatched public/private pair.
const getOrCreateVapidKeys = async (): Promise<{ publicKey: string; privateKey: string }> => {
  // Read through `readKv` rather than `readSecretKv`: this is the one caller
  // that has to tell "no row yet" (generate a keypair) from "a row that will
  // not decrypt" (refuse), and the decrypting reader collapses both to null.
  const stored0 = await readKv(VAPID_KEYS_KV);
  if (stored0) {
    const stored = decryptSecret(kvSecretContext(VAPID_KEYS_KV), stored0);
    if (stored === null) throw new Error(UNREADABLE_VAPID);
    return JSON.parse(stored);
  }

  const generated = webpush.generateVAPIDKeys();
  try {
    await prisma.kV.create({
      data: {
        key: VAPID_KEYS_KV,
        value: encryptSecret(kvSecretContext(VAPID_KEYS_KV), JSON.stringify(generated)),
        updatedAt: new Date(),
      },
    });
    // The "no row" answer from a moment ago is cached; drop it, or the next
    // reader regenerates a second keypair over the top of this one.
    invalidateKv(VAPID_KEYS_KV);
    return generated;
  } catch (error) {
    if (isUniqueConstraintError(error)) {
      // Another concurrent call already created the row; use that one.
      invalidateKv(VAPID_KEYS_KV);
      const existing = await readSecretKv(VAPID_KEYS_KV);
      if (existing) return JSON.parse(existing);
    }
    throw error;
  }
};

export const getPushPublicKey = async (): Promise<string> => {
  const { publicKey, privateKey } = await getOrCreateVapidKeys();
  if (!configured) {
    webpush.setVapidDetails(VAPID_SUBJECT, publicKey, privateKey);
    configured = { publicKey };
  }
  return publicKey;
};

export type PushPayload = {
  title: string;
  body: string;
  /** The path to open. Absent and undefined both mean "no deep link". */
  url?: string | undefined;
};

/** How long one push may take, from connecting to the end of the answer. */
const PUSH_TIMEOUT_MS = 15_000;

/** Fails once `ms` have passed: `timeout` below counts silence only, and a slow drip has none. */
const within = async <T>(ms: number, work: Promise<T>): Promise<T> => {
  let timer: NodeJS.Timeout | undefined;
  try {
    return await Promise.race([
      work,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error("The push service took too long")), ms);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
};

type StoredSubscription = { id: string; endpoint: string; p256dh: string; auth: string };

/**
 * What became of one send: delivered to the push service, or the push service
 * said the subscription is gone (404/410), in which case the row is deleted.
 * Any other failure is thrown.
 */
export type PushSendResult = "sent" | "expired";

// Assumes `getPushPublicKey` has configured web-push already.
//
// The endpoint was checked when it was stored, but a browser chose it and its
// DNS records can change afterwards, so it is checked again and the connection
// is pinned to public addresses.
const sendToSubscription = async (sub: StoredSubscription, json: string): Promise<PushSendResult> => {
  if (!validatePushEndpoint(sub.endpoint)) throw new Error("The push endpoint is not one this server may connect to");
  try {
    await within(
      PUSH_TIMEOUT_MS,
      webpush.sendNotification(
        { endpoint: sub.endpoint, keys: { p256dh: sub.p256dh, auth: sub.auth } },
        json,
        { agent: pushAgent, timeout: PUSH_TIMEOUT_MS }
      )
    );
    return "sent";
  } catch (error) {
    const statusCode = (error as { statusCode?: number }).statusCode;
    if (statusCode === 404 || statusCode === 410) {
      // Subscription expired or was unregistered on the browser side.
      await prisma.pushSubscription.delete({ where: { id: sub.id } }).catch(() => {});
      return "expired";
    }
    throw error;
  }
};

export const sendPushToSubscription = async (
  sub: StoredSubscription,
  payload: PushPayload
): Promise<PushSendResult> => {
  await getPushPublicKey();
  return sendToSubscription(sub, JSON.stringify(payload));
};

export const sendPushToAllSubscriptions = async (
  payload: PushPayload,
  profileId?: string
): Promise<void> => {
  await getPushPublicKey();

  const subscriptions = await prisma.pushSubscription.findMany(
    profileId ? { where: { profileId } } : undefined
  );
  if (subscriptions.length === 0) return;

  const json = JSON.stringify(payload);
  const results = await Promise.allSettled(subscriptions.map((sub) => sendToSubscription(sub, json)));

  const failures = results.filter((r): r is PromiseRejectedResult => r.status === "rejected");
  if (failures.length > 0) {
    throw new AggregateError(
      failures.map((f) => f.reason),
      `${failures.length} of ${subscriptions.length} push notifications failed to send`
    );
  }
};
