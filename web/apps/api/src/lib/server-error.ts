import type { FastifyReply, FastifyRequest } from "fastify";

/** Fastify's own choice of status for a thrown error, made before it has set one. */
const statusOf = (error: unknown, reply: FastifyReply): number => {
  if (reply.statusCode >= 400) return reply.statusCode;
  const { statusCode, status } = (error ?? {}) as { statusCode?: unknown; status?: unknown };
  for (const value of [statusCode, status]) {
    if (typeof value === "number" && value >= 400 && value <= 599) return value;
  }
  return 500;
};

/**
 * What a failure no route handled answers with. A 5xx carries the exception's
 * own text by default, and Prisma's names files, source lines and the
 * database's address, to anyone who can reach a public route. So the detail
 * goes to the log, and the caller gets the id to find it by. Anything below
 * 500 (a malformed body, a rate limit) is about the request and is sent as is.
 *
 * `statusCode` stays in the body: it is how the website tells an unhandled
 * failure from a 5xx a route wrote for a person (its api/client.ts).
 */
export const sendUnhandledError = (error: unknown, request: FastifyRequest, reply: FastifyReply) => {
  const statusCode = statusOf(error, reply);
  if (statusCode < 500) return reply.send(error);
  request.log.error({ err: error, req: request }, "unhandled error");
  return reply.code(statusCode).send({
    statusCode,
    error: "Something went wrong on the server. Its log has the details.",
    code: "internal_error",
    requestId: request.id,
  });
};
