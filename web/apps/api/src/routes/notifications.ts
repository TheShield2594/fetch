import type { FastifyPluginAsync, FastifyRequest } from "fastify";
import { recordAccountEvent } from "../lib/account-events.js";
import { accountScope, ADMIN_REQUIRED_RESPONSE, isAdminRequest } from "../lib/request-auth.js";
import type { NotificationChannelKind } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { resolveProfile } from "../lib/profile.js";
import { SECRET_CONTEXT, decryptSecret, encryptSecret } from "../lib/secret-box.js";
import { type OutboundScope, validateNotificationUrl } from "../lib/ssrf.js";
import { outboundScopeForProfile } from "../lib/integration-owner.js";
import { MAX_URL_LENGTH, uuidSchema } from "../lib/request-schema.js";
import {
  ChannelSendError,
  NOTIFICATION_CHANNEL_KINDS,
  maskChannelUrl,
  sendToChannel,
} from "../lib/notification-channels.js";
import { outboundFailure } from "../lib/outbound-test.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stripTrailingSlashes } from "../lib/strip-trailing-slashes.js";

// A ceiling rather than a considered limit: nobody needs ten notification
// targets per profile, and without one a loop bug in a client could fill the
// table (and then POST to every row on every check).
const MAX_CHANNELS_PER_PROFILE = 10;
const MAX_NAME_LENGTH = 60;
const MAX_TOKEN_LENGTH = 500;

const originOf = (url: string): string | null => {
  try {
    return new URL(url).origin;
  } catch {
    return null;
  }
};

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
  if (kind === "ntfy" && stripTrailingSlashes(parsed.pathname).length <= 1) {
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
    const path = stripTrailingSlashes(parsed.pathname);
    if (!/\/notify(\/[^/]+)?$/.test(path)) {
      return "url must be an Apprise API notify endpoint, e.g. https://apprise.example.com/notify/my-key";
    }
    if (path.endsWith("/notify") && !hasToken) {
      return "the stateless /notify endpoint needs the Apprise URLs to send to (e.g. mailto://…); put them in the token field, or use /notify/<key>";
    }
  }
  return null;
};

// What each request carries (#1434). The kind's failure reads as it always
// has ("kind must be one of: …"); what a URL or token must look like for its
// kind stays in `validateForKind`, with its own sentences.
type ChannelBody = {
  name?: string;
  url?: string;
  token?: string;
  enabled?: boolean;
  adminAlerts?: boolean;
};
const channelFieldsSchema = {
  name: { type: "string" },
  url: { type: "string", maxLength: MAX_URL_LENGTH },
  token: { type: "string" },
  enabled: { type: "boolean" },
  adminAlerts: { type: "boolean" },
} as const;
const createChannelBodySchema = {
  type: "object",
  required: ["kind"],
  properties: { kind: { type: "string", enum: NOTIFICATION_CHANNEL_KINDS }, ...channelFieldsSchema },
} as const;
const updateChannelBodySchema = { type: "object", properties: channelFieldsSchema } as const;
// `NotificationChannel.id` is a uuid column, so a malformed id is rejected by
// Postgres rather than simply matching nothing — an unhandled driver error and
// a 500 where the caller sent a bad request. Authorization never depended on
// this (the `profileId` filter is on every query here); it is the difference
// between a 400 and a logged exception. The params schema refuses one first.
const channelIdParamsSchema = { type: "object", required: ["id"], properties: { id: uuidSchema } } as const;

/**
 * The server's own alerts (lib/admin-alerts.ts) name its jobs and its TVs, so
 * only the admin may point a channel at them. Turning them off is anyone's.
 * Returns the 403 body when the request may not set what it asks for.
 */
const adminAlertsProblem = (request: FastifyRequest, value: boolean | undefined) => {
  if (value && !isAdminRequest(request)) return { status: 403 as const, body: ADMIN_REQUIRED_RESPONSE };
  return null;
};

/**
 * Where a profile's notifications go shows in the account's recent activity:
 * a channel goes on sending after the browser that added it is signed out.
 */
const recordChannelEvent = async (
  request: FastifyRequest,
  kind: "notification_channel_added" | "notification_channel_changed",
  name: string
) => {
  const accountId = accountScope(request);
  if (accountId) await recordAccountEvent(accountId, kind, { request, detail: name });
};

const notificationRoutes: FastifyPluginAsync = async (app) => {
  app.get("/notifications/channels", { preHandler: resolveProfile }, async (request) => {
    const channels = await prisma.notificationChannel.findMany({
      where: { profileId: requireProfileId(request) },
      orderBy: { createdAt: "asc" },
    });
    return { channels: channels.map(publicChannel) };
  });

  app.post<{ Body: ChannelBody & { kind: NotificationChannelKind } }>(
    "/notifications/channels",
    { preHandler: resolveProfile, schema: { body: createChannelBodySchema } },
    async (request, reply) => {
    const body = request.body;
    const kind = body.kind;
    const url = body.url?.trim() ?? "";
    const token = body.token?.trim() || null;

    const problem = validateForKind(kind, url, !!token, await outboundScopeForProfile(requireProfileId(request)));
    if (problem) return reply.code(400).send({ error: problem });
    const alertsProblem = adminAlertsProblem(request, body.adminAlerts);
    if (alertsProblem) return reply.code(alertsProblem.status).send(alertsProblem.body);
    if (token && token.length > MAX_TOKEN_LENGTH) {
      return reply.code(400).send({ error: `token must be at most ${MAX_TOKEN_LENGTH} characters` });
    }

    const name = (body.name?.trim() || DEFAULT_NAMES[kind]).slice(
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
        enabled: body.enabled ?? true,
        adminAlerts: body.adminAlerts === true,
        profileId: requireProfileId(request),
      },
    });

    await recordChannelEvent(request, "notification_channel_added", name);

    return reply.code(201).send({ channel: publicChannel(channel) });
    }
  );

  app.patch<{ Params: { id: string }; Body: ChannelBody }>(
    "/notifications/channels/:id",
    { preHandler: resolveProfile, schema: { params: channelIdParamsSchema, body: updateChannelBodySchema } },
    async (request, reply) => {
      const body = request.body;
      const existing = await prisma.notificationChannel.findFirst({
        where: { id: request.params.id, profileId: requireProfileId(request) },
      });
      if (!existing) return reply.code(404).send({ error: "Channel not found" });

      // Omitting `url` keeps the stored one, which is all the UI can do: it
      // only ever sees the masked form.
      const newUrl = body.url?.trim();
      const url = newUrl ?? readChannelUrl(existing.url);
      // An empty string clears a stored token; omitting the field keeps it,
      // which is what the UI sends back when it never saw the token to begin with.
      const newToken = body.token === undefined ? undefined : body.token.trim() || null;
      // A token is only for the server it was saved with. Kept while the
      // address moved to another one, it would be sent to that one instead,
      // by someone who was never shown it.
      if (newUrl !== undefined && newToken === undefined && existing.token) {
        const storedUrl = readChannelUrl(existing.url);
        if (storedUrl === null || originOf(storedUrl) !== originOf(newUrl)) {
          return reply.code(400).send({
            error: "This channel's saved token is for its old server. Enter the token for the new one too, or an empty one to remove it.",
            code: "channel_token_required",
          });
        }
      }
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
      const alertsProblem = adminAlertsProblem(request, body.adminAlerts);
      if (alertsProblem) return reply.code(alertsProblem.status).send(alertsProblem.body);
      const moved = newUrl !== undefined && newUrl !== readChannelUrl(existing.url);

      const channel = await prisma.notificationChannel.update({
        where: { id: existing.id },
        data: {
          ...(newUrl !== undefined ? { url: storeChannelUrl(newUrl) } : {}),
          token,
          ...(body.name?.trim() ? { name: body.name.trim().slice(0, MAX_NAME_LENGTH) } : {}),
          ...(body.enabled !== undefined ? { enabled: body.enabled } : {}),
          ...(body.adminAlerts !== undefined ? { adminAlerts: body.adminAlerts } : {}),
          // Only the admin may point the server's alerts somewhere, so someone
          // else moving this channel takes it off them.
          ...(moved && !isAdminRequest(request) ? { adminAlerts: false } : {}),
        },
      });
      if (moved) await recordChannelEvent(request, "notification_channel_changed", channel.name);

      return { channel: publicChannel(channel) };
    }
  );

  app.delete<{ Params: { id: string } }>(
    "/notifications/channels/:id",
    { preHandler: resolveProfile, schema: { params: channelIdParamsSchema } },
    async (request, reply) => {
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
    { preHandler: resolveProfile, schema: { params: channelIdParamsSchema } },
    async (request, reply) => {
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
