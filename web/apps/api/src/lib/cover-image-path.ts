/**
 * The address a Home folder cover kept by the website is served at (#1647):
 * `/images/covers/<uuid>.jpg`. Public (the TV loads it without a sign-in, as it
 * loads TMDB artwork); the random id is what keeps it private. Kept apart from
 * lib/cover-images.ts so the auth gate needn't load the image code.
 */
export const COVER_IMAGE_PATH_PREFIX = "/images/covers/";

const UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
const COVER_PATH = new RegExp(`^/images/covers/(${UUID})\\.jpg$`);
/** A cover's id wherever its address appears in a folder's cover URL. */
const COVER_IN_URL = new RegExp(`/images/covers/(${UUID})\\.jpg(?:[?#]|$)`);

export const coverImagePath = (id: string): string => `${COVER_IMAGE_PATH_PREFIX}${id}.jpg`;

export const isCoverImagePath = (url: string): boolean => COVER_PATH.test(url.split("?", 1)[0] ?? url);

/** The id of a cover kept here that `url` (a folder's cover, absolute or not) points at, or null. */
export const coverImageIdIn = (url: unknown): string | null =>
  typeof url === "string" ? (COVER_IN_URL.exec(url)?.[1] ?? null) : null;
