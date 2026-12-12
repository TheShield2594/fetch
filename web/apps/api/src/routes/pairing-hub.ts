import type { FastifyPluginAsync } from "fastify";
import {
  claimHubPairing,
  HUB_POLL_INTERVAL_SEC,
  hubLinkUrl,
  parsePublicAddress,
  pollHubPairing,
  startHubPairing,
  sweepPairingHub,
} from "../lib/pairing-hub.js";

const PAIRING_SECRET_HEADER = "x-pairing-secret";

/**
 * The pairing hub's routes (see `lib/pairing-hub.ts`), registered only on an
 * install with `FETCH_PAIRING_HUB_SERVE=true`. All three are public: a TV has
 * no credential yet, and the claiming website is another install.
 */
const pairingHubRoutes: FastifyPluginAsync = async (app) => {
  // Codes otherwise only go when the next one starts, so an idle hub would keep the last
  // ones (an address, a device name) past the retention PRIVACY.md states.
  const sweeper = setInterval(() => sweepPairingHub(), 60_000);
  sweeper.unref();
  app.addHook("onClose", async () => clearInterval(sweeper));

  // No body schemas: the callers are TVs and other Fetch servers, and a missing
  // or odd field falls back to a default or answers in words those callers
  // already show.
  app.post<{ Body: { name?: unknown; handoffHash?: unknown } | undefined }>(
    "/hub/pair/start",
    { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const body = request.body ?? {};
      const started = startHubPairing({ name: body.name, handoffHash: body.handoffHash, ip: request.ip });
      if (!started.ok) {
        if (started.reason === "invalid") {
          return reply.code(400).send({ error: "handoffHash must be the SHA-256 of a secret, in hex" });
        }
        return reply.code(429).send({ error: "Too many pairings in progress. Try again in a few minutes." });
      }
      return reply.code(201).send({
        code: started.code,
        linkUrl: hubLinkUrl(started.code),
        pollSecret: started.pollSecret,
        expiresAt: new Date(started.expiresAt).toISOString(),
        intervalSec: HUB_POLL_INTERVAL_SEC,
      });
    }
  );

  // Every three seconds is 20 a minute per TV, and an address may have six codes waiting.
  app.get("/hub/pair/poll", { config: { rateLimit: { max: 150, timeWindow: "1 minute" } } }, async (request, reply) => {
    const header = request.headers[PAIRING_SECRET_HEADER];
    const secret = (Array.isArray(header) ? header[0] : header)?.trim();
    if (!secret) return reply.code(400).send({ error: `${PAIRING_SECRET_HEADER} header is required` });
    const poll = pollHubPairing(secret);
    if (poll.status === "expired") return reply.code(404).send({ status: "expired", error: "This code has expired." });
    if (poll.status === "pending") {
      return reply.code(202).send({ status: "pending", expiresAt: new Date(poll.expiresAt).toISOString() });
    }
    return { status: "linked", api: poll.link.api, web: poll.link.web };
  });

  app.post<{ Body: { code?: unknown; api?: unknown; web?: unknown } | undefined }>(
    "/hub/pair/claim",
    { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const body = request.body ?? {};
      const api = parsePublicAddress(body.api);
      if (typeof body.code !== "string" || !api) {
        return reply.code(400).send({ error: "code and api are required" });
      }
      const claim = claimHubPairing(body.code, { api, web: parsePublicAddress(body.web) });
      if (claim.status === "not_found") {
        return reply.code(404).send({ error: "That code is wrong or has expired. Check the TV for a new one." });
      }
      if (claim.status === "taken") return reply.code(409).send({ error: "That code has already been used." });
      return { handoffHash: claim.handoffHash, name: claim.name };
    }
  );
};

export default pairingHubRoutes;
