import { afterEach, vi } from "vitest";
import Fastify, {
  type FastifyInstance,
  type FastifyPluginAsync,
  type FastifyServerOptions,
} from "fastify";
import type { AuthPrincipal } from "../request-auth.js";
import {
  isSchemaValidationError,
  registerRequestSchemas,
  requestSchemaOptions,
} from "../request-schema.js";
import { sendUnhandledError } from "../server-error.js";
import { isTmdbNotConfiguredError } from "../tmdb-errors.js";

/**
 * Builds a Fastify instance carrying one route plugin, and closes it after the
 * test regardless of how the test ended.
 *
 * Closing at the end of a test body — the pattern the older route tests use —
 * is skipped when an assertion throws, so a failing test leaves its instance
 * open. Tracking them here and closing in `afterEach` means a failure reports
 * the assertion rather than the assertion plus whatever the leaked instance
 * does next.
 *
 * The plugin is imported through a callback so `vi.resetModules()` can run
 * first, which is what lets each test see the mock state set up for it.
 */
const openApps = new Set<FastifyInstance>();

afterEach(async () => {
  for (const app of openApps) await app.close();
  openApps.clear();
});

export const buildRouteApp = async (
  loadPlugin: () => Promise<{ default: FastifyPluginAsync }>,
  // A couple of suites need a non-default `bodyLimit` to exercise the 413 path.
  options: FastifyServerOptions = {},
  // Who requests act as, in place of the auth gate, which these apps don't
  // register. `API_TOKEN` by default, as every suite assumed before accounts.
  auth: AuthPrincipal = { kind: "token" }
): Promise<FastifyInstance> => {
  vi.resetModules();
  const { default: routes } = await loadPlugin();
  const app = Fastify({ logger: false, ...requestSchemaOptions, ...options });
  // The same two lines index.ts wires, so a schema-validated route answers a
  // test the way it answers a real caller.
  registerRequestSchemas(app);
  app.addHook("onRequest", async (request) => {
    request.auth = auth;
  });
  app.setErrorHandler((error, request, reply) => {
    if (isSchemaValidationError(error)) return reply.code(400).send({ error: error.message });
    if (isTmdbNotConfiguredError(error)) return reply.code(503).send({ error: error.message, code: error.code });
    return sendUnhandledError(error, request, reply);
  });
  await app.register(routes);
  await app.ready();
  openApps.add(app);
  return app;
};
