import type { FastifyPluginAsync, FastifyReply } from "fastify";
import { resolveProfile } from "../lib/profile.js";
import { isReadOnlyToken } from "../lib/request-auth.js";
import { changeConnectionDetails } from "../lib/connections.js";
import {
  getPlexLinkPending,
  getProfileMediaServer,
  listProfileMediaServers,
  MAX_LIBRARIES,
  MEDIA_SERVER_PROVIDERS,
  MediaServerError,
  type MediaServerDetails,
  pollPlexLink,
  refreshMediaServerLibraries,
  removeMediaServer,
  signInMediaBrowser,
  startPlexLink,
  syncMediaServer,
} from "../lib/media-servers.js";
import { requireProfileId } from "../lib/request-profile.js";
import { withMediaSyncSlot } from "../lib/work-slots.js";
import { MAX_URL_LENGTH, optionalBody, stringParams, uuidSchema } from "../lib/request-schema.js";

// A profile's Plex, Jellyfin and Emby sign-ins, as the TV app keeps them. Every
// route acts on the requesting profile's. Plex signs in with a link code
// entered at plex.tv/link; Jellyfin and Emby with the server's address and a
// user name and password, which is sent to the server once and not stored.

// Sign-ins take a password or ask plex.tv for a code: bounded like the other
// credential routes.
const SIGN_IN_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };
const POLL_RATE_LIMIT = { config: { rateLimit: { max: 60, timeWindow: "1 minute" } } };

// These ask the server for its whole contents, so how much work one is is up to it.
const READ_RATE_LIMIT = { config: { rateLimit: { max: 20, timeWindow: "1 minute" } } };

const idParamsSchema = {
  type: "object",
  required: ["id"],
  properties: { id: uuidSchema },
} as const;
const BY_ID = { schema: { params: idParamsSchema } };

// Types only: missing or blank fields keep "address and username are required".
const signInBodySchema = {
  type: "object",
  properties: {
    address: { type: "string", maxLength: MAX_URL_LENGTH },
    username: { type: "string" },
    password: { type: "string" },
  },
} as const;

// selectedLibraries keeps its hand check, whose one message covers a wrong
// type, a wrong member and too many alike.
const patchBodySchema = {
  type: "object",
  properties: { importWatchState: { type: "boolean" } },
} as const;

const publicServer = (connection: { id: string; provider: string; details: MediaServerDetails; createdAt: Date }) => ({
  id: connection.id,
  provider: connection.provider,
  serverName: connection.details.serverName,
  address: connection.details.address,
  userName: connection.details.userName,
  importWatchState: connection.details.importWatchState,
  lastSyncedAt: connection.details.lastSyncedAt ?? null,
  // null until the server has been asked (a sign-in from before libraries could be chosen): all are read.
  libraries: connection.details.libraries ?? null,
  connectedAt: connection.createdAt.toISOString(),
});

const sendFailure = (reply: FastifyReply, error: unknown, fallback: string) => {
  if (error instanceof MediaServerError) {
    const status = error.kind === "auth" ? 401 : error.kind === "unsupported" || error.kind === "blocked" ? 422 : 502;
    return reply.code(status).send({ error: error.message, code: `server_${error.kind}` });
  }
  return reply.code(502).send({ error: fallback });
};

const mediaServerRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get("/media-servers", async (request) => {
    const [servers, plexLink] = await Promise.all([
      listProfileMediaServers(requireProfileId(request)),
      getPlexLinkPending(requireProfileId(request)),
    ]);
    return { providers: MEDIA_SERVER_PROVIDERS, servers: servers.map(publicServer), plexLink: isReadOnlyToken(request) ? null : plexLink };
  });

  app.post("/media-servers/plex/link", SIGN_IN_RATE_LIMIT, async (request, reply) => {
    try {
      return await startPlexLink(requireProfileId(request));
    } catch (error) {
      request.log.warn({ err: error }, "Plex sign-in could not start");
      return sendFailure(reply, error, "Could not reach plex.tv. Try again in a moment.");
    }
  });

  app.post("/media-servers/plex/link/poll", POLL_RATE_LIMIT, async (request, reply) => {
    try {
      const result = await pollPlexLink(requireProfileId(request));
      const servers = await listProfileMediaServers(requireProfileId(request));
      return { ...result, servers: servers.map(publicServer) };
    } catch (error) {
      request.log.warn({ err: error }, "Plex sign-in check failed");
      return sendFailure(reply, error, "Could not reach plex.tv. Try again in a moment.");
    }
  });

  app.post<{ Params: { provider: string }; Body: { address?: string; username?: string; password?: string } }>(
    "/media-servers/:provider/sign-in",
    { ...optionalBody(signInBodySchema, { params: stringParams("provider") }), ...SIGN_IN_RATE_LIMIT },
    async (request, reply) => {
      const provider = request.params.provider;
      if (provider !== "jellyfin" && provider !== "emby") {
        return reply.code(404).send({ error: "Sign in to Plex with a link code" });
      }
      const address = request.body.address?.trim() ?? "";
      const username = request.body.username?.trim() ?? "";
      const password = request.body.password ?? "";
      if (!address || !username) return reply.code(400).send({ error: "address and username are required" });
      try {
        const details = await signInMediaBrowser(requireProfileId(request), provider, { address, username, password });
        return reply.code(201).send({ serverName: details.serverName, userName: details.userName });
      } catch (error) {
        request.log.warn({ err: error, provider }, "Media server sign-in failed");
        return sendFailure(reply, error, "Could not sign in to the server");
      }
    }
  );

  const patchOptions = optionalBody(patchBodySchema, { params: idParamsSchema });
  type PatchBody = { importWatchState?: boolean; selectedLibraries?: unknown };
  app.patch<{ Params: { id: string }; Body: PatchBody }>("/media-servers/:id", patchOptions, async (request, reply) => {
    const connection = await getProfileMediaServer(requireProfileId(request), request.params.id);
    if (!connection) return reply.code(404).send({ error: "Server not found" });
    const { importWatchState, selectedLibraries } = request.body;
    if (importWatchState === undefined && selectedLibraries === undefined) {
      return reply.code(400).send({ error: "importWatchState or selectedLibraries is required" });
    }
    if (
      selectedLibraries !== undefined &&
      (!Array.isArray(selectedLibraries) ||
        selectedLibraries.length > MAX_LIBRARIES ||
        !selectedLibraries.every((libraryId) => typeof libraryId === "string"))
    ) {
      return reply.code(400).send({ error: "selectedLibraries must be a list of library ids" });
    }
    let unlisted = false;
    // Applied to the stored details as they are now, so a sync finishing meanwhile doesn't undo it.
    const details = await changeConnectionDetails<MediaServerDetails>(connection.id, (current) => {
      let next: MediaServerDetails = { ...current, ...(importWatchState !== undefined ? { importWatchState } : {}) };
      if (selectedLibraries !== undefined) {
        if (!next.libraries) {
          unlisted = true;
          return null;
        }
        // Libraries not named are turned off; ones the server adds later start on.
        const chosen = new Set(selectedLibraries);
        next = { ...next, libraries: next.libraries.map((library) => ({ ...library, selected: chosen.has(library.id) })) };
      }
      return next;
    });
    if (!details) return reply.code(404).send({ error: "Server not found" });
    if (unlisted) return reply.code(409).send({ error: "The server's libraries haven't been listed yet" });
    return publicServer({ ...connection, details });
  });

  // Asks the server for its libraries again (one added since sign-in), keeping what was chosen.
  app.post<{ Params: { id: string } }>("/media-servers/:id/libraries/refresh", { ...BY_ID, ...READ_RATE_LIMIT }, async (request, reply) => {
    const connection = await getProfileMediaServer(requireProfileId(request), request.params.id);
    if (!connection) return reply.code(404).send({ error: "Server not found" });
    try {
      const details = await refreshMediaServerLibraries(connection);
      return publicServer({ ...connection, details });
    } catch (error) {
      request.log.warn({ err: error, provider: connection.provider }, "Listing a media server's libraries failed");
      return sendFailure(reply, error, "Could not list the server's libraries");
    }
  });

  app.post<{ Params: { id: string } }>("/media-servers/:id/sync", { ...BY_ID, ...READ_RATE_LIMIT }, async (request, reply) => {
    const connection = await getProfileMediaServer(requireProfileId(request), request.params.id);
    if (!connection) return reply.code(404).send({ error: "Server not found" });
    return withMediaSyncSlot(request, reply, async () => {
      try {
        return await syncMediaServer(connection, request.log);
      } catch (error) {
        request.log.error({ err: error, provider: connection.provider }, "Media server sync failed");
        return sendFailure(reply, error, "Media server sync failed");
      }
    });
  });

  app.delete<{ Params: { id: string } }>("/media-servers/:id", BY_ID, async (request, reply) => {
    const connection = await getProfileMediaServer(requireProfileId(request), request.params.id);
    if (!connection) return reply.code(404).send({ error: "Server not found" });
    await removeMediaServer(connection);
    return reply.code(204).send();
  });
};

export default mediaServerRoutes;
