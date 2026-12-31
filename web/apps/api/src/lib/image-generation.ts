import { prisma } from "./prisma.js";
import { readSecretKv } from "./secret-store.js";
import { accountOwnerForProfile, outboundScopeForOwner, ownerKvKey, type IntegrationOwner } from "./integration-owner.js";
import { AI_IMAGE_CONFIG_KEY } from "./owner-keys.js";
import { guardedFetch, PUBLIC_ONLY, readBodyBytes, resolveAiProviderUrl, ResponseTooLargeError, type OutboundScope } from "./ssrf.js";
import { encodeCover, storeCover, type TileShape } from "./cover-images.js";

/**
 * Original Home folder covers from the account's own image-generation provider
 * (#1647), set up in Settings beside the AI provider, which only returns text.
 *
 * One request format: OpenAI's `images/generations` (`{model, prompt, n, size}`
 * answered with `data[].b64_json` or `data[].url`), which OpenAI, many hosted
 * services and self-hosted image servers speak. The provider is reached with
 * the AI provider's outbound rules (lib/ssrf.ts): checked before every request,
 * pinned to the checked addresses, no redirects, and a LAN address only for the
 * admin's account. An image it answers with by address is fetched the same way.
 *
 * Every image is billed to the account, so each request makes
 * IMAGES_PER_REQUEST, the account makes at most DAILY_IMAGE_LIMIT a UTC day,
 * and the route is rate limited with the other AI helpers.
 */

export type ImageProviderConfig = {
  url: string;
  headers: Record<string, string>;
  /** Sent with every request: `model` at least; `size` and `quality` when the provider wants others than ours. */
  payload: Record<string, unknown> & { model: string };
};

export const IMAGES_PER_REQUEST = 2;
export const DAILY_IMAGE_LIMIT = 20;
const REQUEST_TIMEOUT_MS = 120_000;
/** The largest image (or JSON answer carrying one) taken from the provider. */
const MAX_PROVIDER_BYTES = 25 * 1024 * 1024;

/** Sizes OpenAI's image models take, nearest each tile's shape; the stored cover is cropped from it. */
const SIZE_FOR_SHAPE: Record<TileShape, string> = {
  POSTER: "1024x1536",
  LANDSCAPE: "1536x1024",
  SQUARE: "1024x1024",
};

export class ImageGenerationNotConfiguredError extends Error {
  constructor() {
    super("No image-generation provider is set up for this account");
    this.name = "ImageGenerationNotConfiguredError";
  }
}

export class ImageQuotaError extends Error {
  constructor() {
    super(`This account has made its ${DAILY_IMAGE_LIMIT} images for today. Try again tomorrow (UTC).`);
    this.name = "ImageQuotaError";
  }
}

/** The provider couldn't be reached, answered with an error, or sent nothing usable. Its reply isn't echoed. */
export class ImageProviderError extends Error {
  constructor(message = "The image-generation provider couldn't be reached or answered with an error.") {
    super(message);
    this.name = "ImageProviderError";
  }
}

export const getImageConfig = async (owner: IntegrationOwner): Promise<ImageProviderConfig | null> => {
  const stored = await readSecretKv(ownerKvKey(AI_IMAGE_CONFIG_KEY, owner));
  if (!stored) return null;
  try {
    const config = JSON.parse(stored) as ImageProviderConfig;
    return config?.url && config.headers && typeof config.payload?.model === "string" && config.payload.model ? config : null;
  } catch {
    return null;
  }
};

export const buildCoverImagePrompt = (title: string, shape: TileShape, rowTitle: string | null): string => {
  const framing = shape === "POSTER" ? "tall portrait" : shape === "LANDSCAPE" ? "wide landscape" : "square";
  return [
    `Cover artwork for a folder tile on a TV app's Home screen. The folder is called "${title.slice(0, 100)}"` +
      (rowTitle ? `, in a row called "${rowTitle.slice(0, 100)}".` : "."),
    "An original, evocative image that says what the folder is at a glance.",
    "No text, letters, numbers, logos or watermarks. No real people's likenesses, film posters or existing characters.",
    `Cinematic lighting and rich colour that reads well small on a dark background. ${framing} composition with the subject centred.`,
  ].join(" ");
};

// ─── Daily allowance ───

const QUOTA_PREFIX = "ai:imageCount:";
const quotaKey = (owner: IntegrationOwner, now: Date) => `${QUOTA_PREFIX}${owner}:${now.toISOString().slice(0, 10)}`;

/**
 * Takes `count` images from `owner`'s allowance for today, in one statement so
 * two requests can't both take the last ones. Throws `ImageQuotaError` (taking
 * nothing) when there aren't that many left; returns how many are left after.
 */
export const reserveImages = async (owner: IntegrationOwner, count: number, now: Date = new Date()): Promise<number> => {
  const key = quotaKey(owner, now);
  await prisma.kV.deleteMany({
    where: { key: { startsWith: QUOTA_PREFIX }, updatedAt: { lt: new Date(now.getTime() - 2 * 24 * 60 * 60 * 1000) } },
  });
  const rows = await prisma.$queryRaw<{ value: string }[]>`
    INSERT INTO "KV" ("key", "value", "updatedAt") VALUES (${key}, ${String(count)}, ${now})
    ON CONFLICT ("key") DO UPDATE SET "value" = (("KV"."value")::int + ${count})::text, "updatedAt" = ${now}
    RETURNING "value"`;
  const used = Number(rows[0]?.value ?? count);
  if (used > DAILY_IMAGE_LIMIT) {
    await releaseImages(owner, count, now);
    throw new ImageQuotaError();
  }
  return DAILY_IMAGE_LIMIT - used;
};

/** Gives back images reserved but not made (the provider failed). */
export const releaseImages = async (owner: IntegrationOwner, count: number, now: Date = new Date()): Promise<void> => {
  if (count <= 0) return;
  await prisma.$executeRaw`
    UPDATE "KV" SET "value" = GREATEST(("value")::int - ${count}, 0)::text WHERE "key" = ${quotaKey(owner, now)}`;
};

// ─── The provider ───

const readCapped = async (response: Response): Promise<Buffer> => {
  const declared = Number(response.headers.get("content-length") ?? "0");
  if (declared > MAX_PROVIDER_BYTES) throw new ImageProviderError("The provider's image was too large.");
  try {
    // Counted after decoding: a small gzip body can hold gigabytes.
    return await readBodyBytes(response, MAX_PROVIDER_BYTES);
  } catch (error) {
    if (error instanceof ResponseTooLargeError) throw new ImageProviderError("The provider's image was too large.");
    throw error;
  }
};

/** One image from the provider, as bytes. */
export const requestImage = async (
  config: ImageProviderConfig,
  scope: OutboundScope,
  prompt: string,
  shape: TileShape
): Promise<Buffer> => {
  if (!(await resolveAiProviderUrl(config.url, undefined, scope))) {
    throw new ImageProviderError("The image-generation provider's address isn't an allowed outbound target.");
  }
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  try {
    // One image a request: some models (DALL·E 3) take no more, and two
    // requests side by side cost what one asking for two would.
    const response = await guardedFetch(config.url, scope, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...config.headers },
      body: JSON.stringify({ size: SIZE_FOR_SHAPE[shape], ...config.payload, prompt, n: 1 }),
      signal: controller.signal,
    });
    if (!response) throw new ImageProviderError("The image-generation provider's address isn't an allowed outbound target.");
    if (!response.ok) throw new ImageProviderError(`The image-generation provider answered with an error (${response.status}).`);
    const answer = JSON.parse((await readCapped(response)).toString("utf8")) as { data?: { b64_json?: unknown; url?: unknown }[] };
    const image = answer.data?.[0];
    if (typeof image?.b64_json === "string" && image.b64_json) return Buffer.from(image.b64_json, "base64");
    if (typeof image?.url === "string" && image.url) {
      // A link the provider hosts for a while: fetched now. Only a link to the
      // provider itself may be on a private network, as that address is one the
      // account typed; anywhere else is the provider's choice.
      const own = URL.canParse(image.url) && new URL(image.url).origin === new URL(config.url).origin;
      const fetched = await guardedFetch(image.url, own ? scope : PUBLIC_ONLY, { signal: controller.signal });
      if (!fetched?.ok) throw new ImageProviderError("Couldn't fetch the image the provider made.");
      return await readCapped(fetched);
    }
    throw new ImageProviderError("The image-generation provider's answer had no image in it.");
  } catch (error) {
    if (error instanceof ImageProviderError) throw error;
    throw new ImageProviderError();
  } finally {
    clearTimeout(timeout);
  }
};

export type GeneratedCovers = { covers: { id: string; path: string }[]; remainingToday: number };

/**
 * IMAGES_PER_REQUEST original covers for a folder called `title`, each kept as
 * a choice (lib/cover-images.ts) until a save of the profile's folders uses
 * it. Images the provider fails to make are given back to the allowance; when
 * none could be made, the provider's failure is what is thrown.
 */
export const generateFolderCovers = async (
  profileId: string,
  title: string,
  shape: TileShape,
  rowTitle: string | null
): Promise<GeneratedCovers> => {
  const owner = await accountOwnerForProfile(profileId);
  const config = owner ? await getImageConfig(owner) : null;
  if (!owner || !config) throw new ImageGenerationNotConfiguredError();
  const scope = await outboundScopeForOwner(owner);
  let remaining = await reserveImages(owner, IMAGES_PER_REQUEST);

  const prompt = buildCoverImagePrompt(title, shape, rowTitle);
  const results = await Promise.allSettled(
    Array.from({ length: IMAGES_PER_REQUEST }, async () => storeCover(profileId, await encodeCover(await requestImage(config, scope, prompt, shape), shape, "generated"), "generated"))
  );
  const covers = results.flatMap((result) => (result.status === "fulfilled" ? [result.value] : []));
  const failed = results.length - covers.length;
  if (failed > 0) {
    await releaseImages(owner, failed);
    remaining += failed;
  }
  if (covers.length === 0) {
    const reason = results.find((result): result is PromiseRejectedResult => result.status === "rejected")?.reason;
    throw reason instanceof ImageProviderError ? reason : new ImageProviderError();
  }
  return { covers, remainingToday: remaining };
};
