import type { FastifyPluginAsync, FastifyRequest } from "fastify";
import { ADMIN_REQUIRED_RESPONSE, isAdminRequest } from "../lib/request-auth.js";
import type { NotificationChannelKind } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { resolveProfile } from "../lib/profile.js";
import { SECRET_CONTEXT, decryptSecret, encryptSecret } from "../lib/secret-box.js";
import { type OutboundScope, validateNotificationUrl } from "../lib/ssrf.js";
import { outboundScopeForProfile } from "../lib/integration-owner.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import {
  ChannelSendError,
  NOTIFICATION_CHANNEL_KINDS,
  isNotificationChannelKind,
  maskChannelUrl,
  sendToChannel,
} from "../lib/notification-channels.js";
import { outboundFailure } from "../lib/outbound-test.js";
import { requireProfileId } from "../lib/request-profile.js";

// A ceiling rather than a considered limit: nobody needs ten notification
// targets per profile, and without one a loop bug in a client could fill the
// table (and then POST to every row on every check).
const MAX_CHANNELS_PER_PROFILE = 10;
const MAX_NAME_LENGTH = 60;
const MAX_TOKEN_LENGTH = 500;

const DEFAULT_NAMES: Record<NotificationChannelKind, string> = {
  ntfy: "ntfy",
  gotify: "Gotify",
  discord: "Discord",
  webhook: "Webhook",
  apprise: "Apprise",
};

const URL_ERROR =
  "url must be an http(s) URL and must not target the cloud-metadata/link-local range";
const PUBLIC_URL_ERROR =
  "url must be a public address: only the admin account's profiles can notify a server on this network";

// `NotificationChannel.id` is a uuid column, so a malformed id is rejected by
// Postgres rather than simply matching nothing — an unhandled driver error and
// a 500 where the caller sent a bad request. Authorization never depended on
// this (the `profileId` filter is on every query here); it is the difference
// between a 400 and a logged exception.
const CHANNEL_ID_ERROR = "id must be a valid UUID";

const readChannelUrl = (stored: string): string | null => decryptSecret(SECRET_CONTEXT.notificationChannelUrl, stored);
const storeChannelUrl = (url: string): string => encryptSecret(SECRET_CONTEXT.notificationChannelUrl, url);

// The token is write-only: it is a credential for someone else's server, and
// nothing in the UI needs it back — only whether one is set. The URL is
// write-only too, for the same reason (a webhook URL is its own secret), and
// comes back masked: enough to recognize, not enough to post to.
// `urlReadable` is false when it was encrypted under an API_TOKEN this
// process no longer has, so the UI can ask for it again.
const publicChannel = (channel: {
  id: string;
  kind: NotificationChannelKind;
  name: string;
  url: string;
  token: string | null;
  enabled: boolean;
  adminAlerts: boolean;
  createdAt: Date;
}) => {
  const url = readChannelUrl(channel.url);
  return {
    id: channel.id,
    kind: channel.kind,
    name: channel.name,
    url: url === null ? "" : maskChannelUrl(url),
    urlReadable: url !== null,
    hasToken: !!channel.token,
    enabled: channel.enabled,
    adminAlerts: channel.adminAlerts,
    createdAt: channel.createdAt.toISOString(),
  };
};

/**
 * Rules a channel's URL/token have to satisfy beyond being a safe outbound
 * target. Returns an error message, or null when the pair is usable.
 *
 * Takes `hasToken` rather than the token itself: nothing here depends on the
 * value, and on a PATCH that leaves the token alone the only thing in hand is
 * the stored ciphertext.
 */
const validateForKind = (
  kind: NotificationChannelKind,
  url: string,
  hasToken: boolean,
  scope: OutboundScope
): string | null => {
  const parsed = validateNotificationUrl(url);
  if (!parsed) return URL_ERROR;
  // Only the admin's profiles may notify a server on this network.
  if (!validateNotificationUrl(url, scope)) return PUBLIC_URL_ERROR;

  // ntfy publishes to a topic, and the topic is the path — posting to the bare
  // server would 404 at send time, hours later and out of sight.
  if (kind === "ntfy" && parsed.pathname.replace(/\/+$/, "").length <= 1) {
    return "url must include the topic, e.g. https://ntfy.sh/my-topic";
  }
  // Gotify rejects an unauthenticated /message outright, so a missing token is
  // a guaranteed failure worth catching at save time.
  if (kind === "gotify" && !hasToken) {
    return "token is required for Gotify (an application token)";
  }
  // The stateless endpoint has no saved services to send to, so without any
  // in the request Apprise answers 4xx at send time.
  if (kind === "apprise") {
    const path = parsed.pathname.replace(/\/+$/, "");
    if (!/\/notify(\/[^/]+)?$/.test(path)) {
      return "url must be an Apprise API notify endpoint, e.g. https://apprise.example.com/notify/my-key";
    }
    if (path.endsWith("/notify") && !hasToken) {
      return "the stateless /notify endpoint needs the Apprise URLs to send to (e.g. mailto://…); put them in the token field, or use /notify/<key>";
    }
  }
  return null;
};

type ChannelBody = {
  kind?: unknown;
  name?: unknown;
  url?: unknown;
  token?: unknown;
  enabled?: unknown;
  adminAlerts?: unknown;
};

/**
 * The server's own alerts (lib/admin-alerts.ts) name its jobs and its TVs, so
 * only the admin may point a channel at them. Turning them off is anyone's.
 * Returns the 403 body when the request may not set what it asks for.
 */
const adminAlertsProblem = (request: FastifyRequest, value: unknown) => {
  if (value === undefined) return null;
  if (typeof value !== "boolean") return { status: 400 as const, body: { error: "adminAlerts must be true or false" } };
  if (value && !isAdminRequest(request)) return { status: 403 as const, body: ADMIN_REQUIRED_RESPONSE };
  return null;
};

const notificationRoutes: FastifyPluginAsync = async (app) => {
  app.get("/notifications/channels", { preHandler: resolveProfile }, async (request) => {
    const channels = await prisma.notificationChannel.findMany({
      where: { profileId: requireProfileId(request) },
      orderBy: { createdAt: "asc" },
    });
    return { channels: channels.map(publicChannel) };
  });

  app.post<{ Body: unknown }>("/notifications/channels", { preHandler: resolveProfile }, async (request, reply) => {
    const body = request.body as ChannelBody | null;

    if (!isNotificationChannelKind(body?.kind)) {
      return reply.code(400).send({ error: `kind must be one of: ${NOTIFICATION_CHANNEL_KINDS.join(", ")}` });
    }
    const kind = body.kind;
    const url = typeof body.url === "string" ? body.url.trim() : "";
    const token = typeof body.token === "string" && body.token.trim() ? body.token.trim() : null;

    const problem = validateForKind(kind, url, !!token, await outboundScopeForProfile(requireProfileId(request)));
    if (problem) return reply.code(400).send({ error: problem });
    const alertsProblem = adminAlertsProblem(request, body.adminAlerts);
    if (alertsProblem) return reply.code(alertsProblem.status).send(alertsProblem.body);
    if (token && token.length > MAX_TOKEN_LENGTH) {
      return reply.code(400).send({ error: `token must be at most ${MAX_TOKEN_LENGTH} characters` });
    }

    const name = (typeof body.name === "string" && body.name.trim() ? body.name.trim() : DEFAULT_NAMES[kind]).slice(
      0,
      MAX_NAME_LENGTH
    );

    const existing = await prisma.notificationChannel.count({ where: { profileId: requireProfileId(request) } });
    if (existing >= MAX_CHANNELS_PER_PROFILE) {
      return reply
        .code(400)
        .send({ error: `A profile can have at most ${MAX_CHANNELS_PER_PROFILE} notification channels` });
    }

    const channel = await prisma.notificationChannel.create({
      data: {
        kind,
        name,
        url: storeChannelUrl(url),
        token: token && encryptSecret(SECRET_CONTEXT.notificationChannelToken, token),
        enabled: body.enabled === undefined ? true : body.enabled !== false,
        adminAlerts: body.adminAlerts === true,
        profileId: requireProfileId(request),
      },
    });

    return reply.code(201).send({ channel: publicChannel(channel) });
  });

  app.patch<{ Params: { id: string }; Body: unknown }>(
    "/notifications/channels/:id",
    { preHandler: resolveProfile },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) {
        return reply.code(400).send({ error: CHANNEL_ID_ERROR });
      }
      const body = request.body as ChannelBody | null;
      const existing = await prisma.notificationChannel.findFirst({
        where: { id: request.params.id, profileId: requireProfileId(request) },
      });
      if (!existing) return reply.code(404).send({ error: "Channel not found" });

      // Omitting `url` keeps the stored one, which is all the UI can do: it
      // only ever sees the masked form.
      const newUrl = typeof body?.url === "string" ? body.url.trim() : undefined;
      const url = newUrl ?? readChannelUrl(existing.url);
      // An empty string clears a stored token; omitting the field keeps it,
      // which is what the UI sends back when it never saw the token to begin with.
      const newToken =
        body?.token === undefined
          ? undefined
          : typeof body.token === "string" && body.token.trim()
            ? body.token.trim()
            : null;
      // Kept tokens stay as they are on disk — already encrypted, and nothing
      // here needs to read one back to decide whether the channel is valid.
      const token =
        newToken === undefined
          ? existing.token
          : newToken && encryptSecret(SECRET_CONTEXT.notificationChannelToken, newToken);

      if (url === null) {
        // Encrypted under an API_TOKEN this process no longer has. Renaming or
        // pausing the channel needs no URL; changing its token does, since the
        // pair is validated together.
        if (newToken !== undefined) {
          return reply.code(400).send({
            error: "The stored URL can't be read since the encryption key (FETCH_SECRET_KEY or API_TOKEN) changed; enter the URL again along with the token",
          });
        }
      } else {
        const problem = validateForKind(existing.kind, url, !!token, await outboundScopeForProfile(requireProfileId(request)));
        if (problem) return reply.code(400).send({ error: problem });
      }
      if (newToken && newToken.length > MAX_TOKEN_LENGTH) {
        return reply.code(400).send({ error: `token must be at most ${MAX_TOKEN_LENGTH} characters` });
      }
      const alertsProblem = adminAlertsProblem(request, body?.adminAlerts);
      if (alertsProblem) return reply.code(alertsProblem.status).send(alertsProblem.body);

      const channel = await prisma.notificationChannel.update({
        where: { id: existing.id },
        data: {
          ...(newUrl !== undefined ? { url: storeChannelUrl(newUrl) } : {}),
          token,
          ...(typeof body?.name === "string" && body.name.trim()
            ? { name: body.name.trim().slice(0, MAX_NAME_LENGTH) }
            : {}),
          ...(typeof body?.enabled === "boolean" ? { enabled: body.enabled } : {}),
          ...(typeof body?.adminAlerts === "boolean" ? { adminAlerts: body.adminAlerts } : {}),
        },
      });

      return { channel: publicChannel(channel) };
    }
  );

  app.delete<{ Params: { id: string } }>(
    "/notifications/channels/:id",
    { preHandler: resolveProfile },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) {
        return reply.code(400).send({ error: CHANNEL_ID_ERROR });
      }
      const { count } = await prisma.notificationChannel.deleteMany({
        where: { id: request.params.id, profileId: requireProfileId(request) },
      });
      if (count === 0) return reply.code(404).send({ error: "Channel not found" });
      return { deleted: true };
    }
  );

  // Sending for real is the only check worth anything here: the failures people
  // hit are a wrong topic, a rejected token or a server that isn't reachable
  // from the container, and none of those are visible from the URL alone.
  app.post<{ Params: { id: string } }>(
    "/notifications/channels/:id/test",
    { preHandler: resolveProfile },
    async (request, reply) => {
      if (!UUID_V4_PATTERN.test(request.params.id)) {
        return reply.code(400).send({ error: CHANNEL_ID_ERROR });
      }
      const channel = await prisma.notificationChannel.findFirst({
        where: { id: request.params.id, profileId: requireProfileId(request) },
      });
      if (!channel) return reply.code(404).send({ error: "Channel not found" });

      try {
        await sendToChannel(
          channel,
          {
            event: "test",
            title: "Fetch test notification",
            body: "If you can read this, Fetch can reach this channel.",
            path: "/settings",
          },
          await outboundScopeForProfile(requireProfileId(request))
        );
        return { success: true };
      } catch (error) {
        // The status code and the socket error stay here. Handing them back
        // would let an API_TOKEN holder — an XSS'd tab, say — point a channel
        // at each address on the LAN in turn and read off which ports are
        // open, closed and filtered. The operator still gets the detail, in
        // the place operators look.
        request.log.warn({ err: error, channelId: channel.id }, "Notification channel test failed");
        return error instanceof ChannelSendError
          ? outboundFailure(error.outcome, error.publicMessage)
          : outboundFailure("failed");
      }
    }
  );
};

export default notificationRoutes;
