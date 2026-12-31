import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { recordAccountEvent } from "../lib/account-events.js";
import { refuseWithoutPassword } from "../lib/own-password.js";
import { prisma } from "../lib/prisma.js";
import { mintWebhookKey, revokeWebhookKey } from "../lib/webhook-key.js";

// Each account's own key for the Plex/Jellyfin/Emby webhooks. It goes in the
// webhook URL in place of WEBHOOK_SECRET, and puts plays in that account's
// profiles only. Kept as a hash, so the key is shown once, when it is made.

const CREDENTIAL_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };

const signedInAccount = (request: FastifyRequest, reply: FastifyReply): string | null => {
  if (request.auth?.kind === "session") return request.auth.accountId;
  void reply.code(400).send({ error: "Sign in to the website to manage your webhook key" });
  return null;
};

const webhookKeyRoutes: FastifyPluginAsync = async (app) => {
  app.get("/auth/webhook-key", async (request, reply) => {
    const accountId = signedInAccount(request, reply);
    if (!accountId) return reply;
    const account = await prisma.account.findUnique({
      where: { id: accountId },
      select: { webhookKeyHash: true, webhookKeyCreatedAt: true, webhookKeyLastUsedAt: true },
    });
    return {
      configured: Boolean(account?.webhookKeyHash),
      createdAt: account?.webhookKeyCreatedAt ?? null,
      // When a media server last reached a webhook with this key; null if none has.
      lastUsedAt: account?.webhookKeyLastUsedAt ?? null,
    };
  });

  // Makes a key, or replaces the one there is: the old one stops working. It
  // outlives the browser it is made in, so it takes the password. No body
  // schema, so a page from before that is told what is missing.
  app.post<{ Body: { currentPassword?: unknown } | null }>("/auth/webhook-key", CREDENTIAL_RATE_LIMIT, async (request, reply) => {
    const accountId = signedInAccount(request, reply);
    if (!accountId) return reply;
    const refused = await refuseWithoutPassword(request, request.body?.currentPassword);
    if (refused) return reply.code(refused.status).send(refused.body);
    await recordAccountEvent(accountId, "webhook_key_created", { request });
    return reply.code(201).send(await mintWebhookKey(accountId));
  });

  app.delete("/auth/webhook-key", async (request, reply) => {
    const accountId = signedInAccount(request, reply);
    if (!accountId) return reply;
    await revokeWebhookKey(accountId);
    await recordAccountEvent(accountId, "webhook_key_removed", { request });
    return reply.code(204).send();
  });
};

export default webhookKeyRoutes;
