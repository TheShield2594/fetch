/** POST /data/clear (#1436): clearing a profile's history or ratings. */
import type { FastifyReply, FastifyRequest } from "fastify";
import { prisma } from "../prisma.js";
import { requireProfileId } from "../request-profile.js";

// Clears the active profile's watch history (with the progress worked out
// from it and its resume points) or its ratings, short of deleting the
// profile. Lists and settings are left alone.
export async function clearProfileData(
  request: FastifyRequest<{ Body: { history?: unknown; ratings?: unknown } | undefined }>,
  reply: FastifyReply
) {
  const profileId = requireProfileId(request);
  const body = request.body ?? {};
  const history = body.history === true;
  const ratings = body.ratings === true;
  if (!history && !ratings) return reply.code(400).send({ error: "Choose history, ratings or both" });

  const cleared = await prisma.$transaction(async (tx) => {
    const counts = { watchEvents: 0, seriesProgress: 0, playbackProgress: 0, ratings: 0 };
    if (history) {
      counts.watchEvents = (await tx.watchEvent.deleteMany({ where: { profileId } })).count;
      counts.seriesProgress = (await tx.seriesProgress.deleteMany({ where: { profileId } })).count;
      counts.playbackProgress = (await tx.playbackProgress.deleteMany({ where: { profileId } })).count;
      await tx.checkIn.deleteMany({ where: { profileId } });
    }
    if (ratings) counts.ratings = (await tx.rating.deleteMany({ where: { profileId } })).count;
    return counts;
  });
  return { cleared };
}
