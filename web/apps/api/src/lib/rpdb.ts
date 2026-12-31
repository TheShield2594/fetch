import type { FastifyRequest } from "fastify";
import { isServiceRequest } from "./service-request.js";
import { readSecretKv } from "./secret-store.js";
import type { StremioMetaPreview } from "./types.js";
import { isImdbId } from "./content-id.js";

const RPDB_API_KEY_KV = "rpdb:apiKey";
export const RPDB_BASE_URL = "https://api.ratingposterdb.com";

export const getRpdbApiKey = async (): Promise<string | null> => {
  const stored = await readSecretKv(RPDB_API_KEY_KV);
  return stored?.trim() || null;
};

/**
 * The key for the posters in an answer to `request`: none for the addon
 * service, which puts RPDB's posters in itself, and only for a signed address.
 * The key is in every such URL, so one handed over here would reach whoever
 * opens a keyless addon address.
 */
export const rpdbKeyFor = async (request: FastifyRequest): Promise<string | null> =>
  isServiceRequest(request) ? null : getRpdbApiKey();

export const buildRpdbPosterUrl = (rpdbKey: string, imdbId: string): string =>
  `${RPDB_BASE_URL}/${encodeURIComponent(rpdbKey)}/imdb/poster-default/${encodeURIComponent(imdbId)}.jpg`;

export const withRpdbPoster = (
  imdbId: string,
  fallback: string | null | undefined,
  rpdbKey: string | null
): string | null =>
  // RPDB posters are looked up by IMDb id; a title known by another id keeps its own.
  rpdbKey && isImdbId(imdbId) ? buildRpdbPosterUrl(rpdbKey, imdbId) : (fallback ?? null);

export const applyRpdbToMetaList = (
  metas: StremioMetaPreview[],
  rpdbKey: string | null
): StremioMetaPreview[] => {
  if (!rpdbKey) return metas;
  return metas.map((m) => (isImdbId(m.id) ? { ...m, poster: buildRpdbPosterUrl(rpdbKey, m.id) } : m));
};

export { RPDB_API_KEY_KV };
