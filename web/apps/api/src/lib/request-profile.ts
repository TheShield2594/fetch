import type { FastifyRequest } from "fastify";

/**
 * The profile `resolveProfile` or `resolveProfileParam` chose for this request. Throws when
 * neither ran: an unset id must never reach a query, where Prisma reads `profileId: undefined`
 * as "any profile".
 */
export const requireProfileId = (request: FastifyRequest): string => {
  const { profileId } = request;
  if (!profileId) throw new Error(`${request.method} ${request.routeOptions.url ?? request.url} has no profile: resolveProfile did not run`);
  return profileId;
};
