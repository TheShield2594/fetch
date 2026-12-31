import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { prisma } from "../lib/prisma.js";
import { getPushPublicKey, sendPushToSubscription } from "../lib/push.js";
import { ownsProfile, resolveProfile } from "../lib/profile.js";
import { resolvePushEndpoint } from "../lib/ssrf.js";
import { requireProfileId } from "../lib/request-profile.js";
import { MAX_URL_LENGTH, NON_BLANK } from "../lib/request-schema.js";

// A browser's push endpoint. Blank is refused here; whether it is a real push
// service's https URL is resolvePushEndpoint's call, in the handler.
const endpointSchema = { type: "string", pattern: NON_BLANK, maxLength: MAX_URL_LENGTH } as const;

/** More browsers than one person has. The oldest goes when another is added. */
const MAX_SUBSCRIPTIONS_PER_PROFILE = 20;

const endpointBodySchema = {
  type: "object",
  required: ["endpoint"],
  properties: { endpoint: endpointSchema },
} as const;

type EndpointBody = { endpoint: string };

const subscribeBodySchema = {
  type: "object",
  required: ["endpoint", "keys"],
  properties: {
    endpoint: endpointSchema,
    keys: {
      type: "object",
      required: ["p256dh", "auth"],
      properties: {
        p256dh: { type: "string", minLength: 1, maxLength: 256 },
        auth: { type: "string", minLength: 1, maxLength: 256 },
      },
    },
  },
} as const;

type SubscribeBody = { endpoint: string; keys: { p256dh: string; auth: string } };

const sessionIdOf = (request: FastifyRequest): string | null =>
  request.auth?.kind === "session" ? request.auth.sessionId : null;

const pushRoutes: FastifyPluginAsync = async (app) => {
  app.get("/push/public-key", async () => {
    const publicKey = await getPushPublicKey();
    return { publicKey };
  });

  // Only a browser takes push: a script's token or a TV has no use for it, and
  // alerts sent on would outlive it.
  const requireBrowser = async (request: FastifyRequest, reply: FastifyReply) => {
    if (request.auth?.kind === "pat" || request.auth?.kind === "device") {
      return reply.code(403).send({ error: "Turn push on from the website, in the browser it is for", code: "session_required" });
    }
  };
  const subscribeOptions = {
    preHandler: [requireBrowser, resolveProfile],
    schema: { body: subscribeBodySchema },
    config: { rateLimit: { max: 20, timeWindow: "1 minute" } },
  };
  app.post<{ Body: SubscribeBody }>("/push/subscribe", subscribeOptions, async (request, reply) => {
    const endpoint = request.body.endpoint.trim();
    const { p256dh, auth } = request.body.keys;

    // Real push subscriptions only ever point at a browser vendor's push
    // service (e.g. fcm.googleapis.com, updates.push.services.mozilla.com) over
    // https. Rejecting anything else — including public names that resolve to a
    // private address — stops a stolen API token from turning the periodic
    // notification job into an SSRF proxy against internal/loopback addresses.
    if (!(await resolvePushEndpoint(endpoint))) {
      return reply.code(400).send({ error: "endpoint must be a valid https push service URL" });
    }

    const profileId = requireProfileId(request);
    const owned = { p256dh, auth, profileId, sessionId: sessionIdOf(request) };
    await prisma.pushSubscription.upsert({ where: { endpoint }, create: { endpoint, ...owned }, update: owned });
    const extra = await prisma.pushSubscription.findMany({
      where: { profileId, endpoint: { not: endpoint } },
      orderBy: { createdAt: "desc" },
      skip: MAX_SUBSCRIPTIONS_PER_PROFILE - 1,
      select: { id: true },
    });
    if (extra.length > 0) await prisma.pushSubscription.deleteMany({ where: { id: { in: extra.map(({ id }) => id) } } });

    return reply.code(201).send({ subscribed: true });
  });

  // Which profile this browser's alerts go to. A push subscription belongs to
  // the browser, not to a profile: there is one per browser, and subscribing
  // from another profile moves it (#1152). So Settings asks here and says so,
  // rather than re-registering on every visit, which silently moved the alerts
  // to whoever last opened the page.
  //
  // A POST because the endpoint is the subscription's address, and it does not
  // belong in a URL that proxies log. Another account's profile is not named:
  // all this browser learns is that its alerts go somewhere it can't see.
  const endpointOptions = { preHandler: resolveProfile, schema: { body: endpointBodySchema } };
  app.post<{ Body: EndpointBody }>("/push/status", endpointOptions, async (request) => {
    const endpoint = request.body.endpoint.trim();

    const subscription = await prisma.pushSubscription.findUnique({
      where: { endpoint },
      select: { sessionId: true, profile: { select: { id: true, name: true, accountId: true } } },
    });
    if (!subscription) return { registered: false, thisProfile: false, profileName: null };
    const { profile } = subscription;
    const thisProfile = profile.id === request.profileId;
    // Signed in again since, or subscribed before sign-ins were noted: it goes
    // with the sign-in this browser has now.
    const sessionId = sessionIdOf(request);
    if (thisProfile && sessionId && subscription.sessionId !== sessionId) {
      await prisma.pushSubscription.updateMany({ where: { endpoint, profileId: profile.id }, data: { sessionId } });
    }
    return {
      registered: true,
      thisProfile,
      profileName: thisProfile || ownsProfile(request, profile) ? profile.name : null,
    };
  });

  // Sends one notification to this browser's subscription and no other, so
  // "is push working here?" has an answer short of waiting for an episode to
  // air. Another profile's subscription is a 404, the same as no subscription:
  // this browser's alerts go there, and testing them is that profile's to do.
  app.post<{ Body: EndpointBody }>(
    "/push/test",
    { ...endpointOptions, config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const endpoint = request.body.endpoint.trim();

      const subscription = await prisma.pushSubscription.findUnique({ where: { endpoint } });
      if (!subscription || subscription.profileId !== request.profileId) {
        return reply.code(404).send({ error: "No push subscription for this browser on this profile" });
      }

      try {
        const result = await sendPushToSubscription(subscription, {
          title: "Fetch",
          body: "Test notification: push works in this browser.",
          url: "/settings",
        });
        // The push service no longer knows this browser: the row is gone, and
        // turning push on again is what makes a new one.
        return result === "expired" ? { sent: false, expired: true } : { sent: true };
      } catch (error) {
        request.log.warn({ err: error }, "Push test notification failed");
        return reply.code(502).send({ error: "The push service didn't accept the notification. Try again shortly." });
      }
    }
  );

  app.post<{ Body: EndpointBody }>("/push/unsubscribe", endpointOptions, async (request) => {
    const endpoint = request.body.endpoint.trim();

    await prisma.pushSubscription.deleteMany({ where: { endpoint, profileId: requireProfileId(request) } });
    return { subscribed: false };
  });
};

export default pushRoutes;
