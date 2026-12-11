import type { FastifyReply, FastifyRequest } from "fastify";

/** preHandler for the `/devices/me` routes: only a paired device's own token gets through. */
export const requireDevice = async (request: FastifyRequest, reply: FastifyReply) => {
  if (!request.deviceId) {
    return reply.code(403).send({ error: "Only a paired device can use this route", code: "device_token_required" });
  }
};
