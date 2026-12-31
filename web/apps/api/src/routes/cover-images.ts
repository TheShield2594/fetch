import type { FastifyPluginAsync } from "fastify";
import { refuseHelpGrant, resolveProfileParam } from "../lib/profile.js";
import { requireProfileId } from "../lib/request-profile.js";
import { isCoverImagePath } from "../lib/cover-image-path.js";
import { CoverImageError, MAX_COVER_INPUT_BYTES, TILE_SHAPES, encodeCover, readCover, storeCover, type TileShape } from "../lib/cover-images.js";

/**
 * Home folder covers kept by the website (#1647; lib/cover-images.ts).
 *
 * `GET /images/covers/<id>.jpg` serves one, without a sign-in: the TV loads it
 * as it loads TMDB artwork, and the random id is what keeps it private (the
 * auth gate lets exactly this path through). Each id's image never changes, so
 * it is cached for a year.
 *
 * `POST /profiles/:id/collections/cover-images` takes an image uploaded from
 * the website, sized and re-encoded for the folder's tile, and answers with the
 * path it is served at; it is kept once a save of the profile's folders uses it.
 */

/** Base64 of the largest image taken, plus room for the JSON around it. */
const UPLOAD_BODY_LIMIT = Math.ceil((MAX_COVER_INPUT_BYTES * 4) / 3) + 64 * 1024;

const uploadBodySchema = {
  type: "object",
  required: ["data", "shape"],
  properties: {
    // The file's bytes, base64 (a data: URL's prefix is allowed).
    data: { type: "string", minLength: 1, maxLength: UPLOAD_BODY_LIMIT },
    shape: { type: "string", enum: TILE_SHAPES },
  },
} as const;

const coverImageRoutes: FastifyPluginAsync = async (app) => {
  app.get<{ Params: { file: string } }>("/images/covers/:file", async (request, reply) => {
    const path = `/images/covers/${request.params.file}`;
    if (!isCoverImagePath(path)) return reply.code(404).send({ error: "Not found" });
    const cover = await readCover(request.params.file.slice(0, -".jpg".length));
    if (!cover) return reply.code(404).send({ error: "Not found" });
    return reply
      .header("Content-Type", cover.contentType)
      .header("Cache-Control", "public, max-age=31536000, immutable")
      // The website shows it from its own origin, and the TV from anywhere.
      .header("Cross-Origin-Resource-Policy", "cross-origin")
      .send(Buffer.from(cover.data));
  });

  app.post<{ Params: { id: string }; Body: { data: string; shape: TileShape } }>(
    "/profiles/:id/collections/cover-images",
    {
      preHandler: [resolveProfileParam, refuseHelpGrant],
      bodyLimit: UPLOAD_BODY_LIMIT + 1024,
      schema: { body: uploadBodySchema },
      config: { rateLimit: { max: 20, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const base64 = request.body.data.replace(/^data:[^,]*,/, "");
      const input = Buffer.from(base64, "base64");
      try {
        const stored = await storeCover(profileId, await encodeCover(input, request.body.shape, "upload"), "upload");
        return reply.code(201).send(stored);
      } catch (error) {
        if (error instanceof CoverImageError) return reply.code(400).send({ error: error.message, code: "invalid_image" });
        throw error;
      }
    }
  );
};

export default coverImageRoutes;
