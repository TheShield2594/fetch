import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { getPushPublicKey } from "../lib/push.js";
import { ownsProfile, resolveProfile } from "../lib/profile.js";
import { resolvePushEndpoint } from "../lib/ssrf.js";

type SubscribeBody = {
  endpoint?: unknown;
  keys?: { p256dh?: unknown; auth?: unknown };
};

const pushRoutes: FastifyPluginAsync = async (app) => {
  app.get("/push/public-key", async () => {
    const publicKey = await getPushPublicKey();
    return { publicKey };
  });

  app.post<{ Body: unknown }>("/push/subscribe", { preHandler: resolveProfile }, async (request, reply) => {
    const body = request.body as SubscribeBody | null;
    const endpoint = typeof body?.endpoint === "string" ? body.endpoint.trim() : "";
    const p256dh = typeof body?.keys?.p256dh === "string" ? body.keys.p256dh : "";
    const auth = typeof body?.keys?.auth === "string" ? body.keys.auth : "";

    if (!endpoint || !p256dh || !auth) {
      return reply.code(400).send({ error: "endpoint and keys.p256dh/keys.auth are required" });
    }
    // Real push subscriptions only ever point at a browser vendor's push
    // service (e.g. fcm.googleapis.com, updates.push.services.mozilla.com) over
    // https. Rejecting anything else — including public names that resolve to a
    // private address — stops a stolen API token from turning the periodic
    // notification job into an SSRF proxy against internal/loopback addresses.
    if (!(await resolvePushEndpoint(endpoint))) {
      return reply.code(400).send({ error: "endpoint must be a valid https push service URL" });
    }

    await prisma.pushSubscription.upsert({
      where: { endpoint },
      create: { endpoint, p256dh, auth, profileId: request.profileId! },
      update: { p256dh, auth, profileId: request.profileId! },
    });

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
  app.post<{ Body: unknown }>("/push/status", { preHandler: resolveProfile }, async (request, reply) => {
    const body = request.body as { endpoint?: unknown } | null;
    const endpoint = typeof body?.endpoint === "string" ? body.endpoint.trim() : "";
    if (!endpoint) {
      return reply.code(400).send({ error: "endpoint is required" });
    }

    const subscription = await prisma.pushSubscription.findUnique({
      where: { endpoint },
      select: { profile: { select: { id: true, name: true, accountId: true } } },
    });
    if (!subscription) return { registered: false, thisProfile: false, profileName: null };
    const { profile } = subscription;
    const thisProfile = profile.id === request.profileId;
    return {
      registered: true,
      thisProfile,
      profileName: thisProfile || ownsProfile(request, profile) ? profile.name : null,
    };
  });

  app.post<{ Body: unknown }>("/push/unsubscribe", { preHandler: resolveProfile }, async (request, reply) => {
    const body = request.body as { endpoint?: unknown } | null;
    const endpoint = typeof body?.endpoint === "string" ? body.endpoint.trim() : "";
    if (!endpoint) {
      return reply.code(400).send({ error: "endpoint is required" });
    }

    await prisma.pushSubscription.deleteMany({ where: { endpoint, profileId: request.profileId! } });
    return { subscribed: false };
  });
};

export default pushRoutes;
